package com.eam.core;

import static com.eam.core.CoreData.*;
import static org.springframework.http.HttpStatus.*;

import com.eam.security.Access;
import com.eam.security.Access.CurrentUser;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/modeling/workspace")
class ModelWorkspaceController {
    private final CoreData data;
    private final Modeling modeling;
    private final String headquarters;

    ModelWorkspaceController(CoreData data, Modeling modeling, @Value("${eam.modeling.headquarters-org:}") String headquarters) {
        this.data = data;
        this.modeling = modeling;
        this.headquarters = headquarters;
    }

    private boolean global(CurrentUser actor) {
        return !headquarters.isBlank() && headquarters.equals(actor.orgId()) && "ADMIN".equals(actor.role());
    }

    @GetMapping("/spaces")
    List<String> spaces() {
        var actor = Access.user();
        return global(actor) ? data.jdbc.queryForList("SELECT org_id FROM eam_org_scope ORDER BY org_id", String.class)
                : List.of(actor.orgId());
    }

    record Totals(String org, long assets, long drafts) {}

    @GetMapping("/totals")
    List<Totals> totals() {
        if (!global(Access.user())) throw error(FORBIDDEN,"Headquarters administrator required");
        return data.jdbc.query("""
                SELECT s.org_id,
                  (SELECT COUNT(*) FROM eam_baseline_member b WHERE b.org_id=s.org_id AND b.baseline_id=s.current_baseline_id),
                  (SELECT COUNT(*) FROM eam_draft d WHERE d.org_id=s.org_id AND d.status='DRAFT')
                FROM eam_org_scope s ORDER BY s.org_id
                """, (rs,n) -> new Totals(rs.getString(1),rs.getLong(2),rs.getLong(3)));
    }

    record View(Graph graph, Map<String, OffsetDateTime> created, int drafts) {}

    @GetMapping("/spaces/{org}")
    @Transactional(readOnly = true)
    public View space(@PathVariable String org, @RequestParam(defaultValue = "false") boolean compact) {
        var actor = Access.user();
        if (!actor.orgId().equals(org) && !global(actor)) throw error(FORBIDDEN, "Organization outside scope");
        var baseline = data.baseline(resourceId(org, "org"), false);
        var created = new java.util.HashMap<String, OffsetDateTime>();
        data.jdbc.query("""
                SELECT v.asset_id, MIN(v.created_at) FROM eam_asset_version v
                JOIN eam_baseline_member b ON b.org_id=v.org_id AND b.asset_id=v.asset_id
                WHERE v.org_id=? AND b.baseline_id=? GROUP BY v.asset_id
                """, rs -> { created.put(rs.getString(1), rs.getObject(2, OffsetDateTime.class)); }, org, baseline);
        int count = data.jdbc.queryForObject("SELECT COUNT(*) FROM eam_draft WHERE org_id=? AND status='DRAFT'", Integer.class, org);
        return new View(data.graph(org, baseline, "", compact), created, count);
    }

    record Initial(Modeling.NewDraft draft, List<Modeling.EditRelation> relations, Integer baseVersion) {}

    @PostMapping("/drafts")
    @Transactional
    public Modeling.Draft start(@RequestBody Initial initial) {
        Access.require("ADMIN", "DESIGNER");
        if (initial.draft() == null) throw error(BAD_REQUEST,"Draft required");
        var actor = Access.user();
        if (initial.draft().assetId()!=null) {
            data.baseline(actor.orgId(),true);
            var current=data.currentAsset(actor.orgId(),resourceId(initial.draft().assetId(),"assetId"));
            if (!Integer.valueOf(current.version()).equals(initial.baseVersion()))
                throw error(CONFLICT,"基线资产已更新，请重新加载后核对变更");
        }
        var draft = modeling.create(actor, initial.draft());
        if (initial.relations() == null || (initial.relations().isEmpty() && draft.relations().isEmpty())) return draft;
        return modeling.edit(actor,draft.id(),new Modeling.EditDraft(draft.revision(),null,null,initial.relations(),false));
    }

    record Snapshot(String id, String title, int revision, OffsetDateTime createdAt) {}
    record Capture(Integer revision, String title) {}
    private static final String SCOPE = " FROM eam_model_snapshot WHERE org_id=? AND author_id=? AND draft_id=?";

    private Modeling.DraftRow owned(String draft) {
        Access.require("ADMIN", "DESIGNER");
        return modeling.ownedDraft(Access.user(), resourceId(draft, "draft"));
    }

    @GetMapping("/{draft}/snapshots")
    List<Snapshot> history(@PathVariable String draft) {
        owned(draft);
        var actor = Access.user();
        return data.jdbc.query("SELECT id,title,revision,created_at" + SCOPE + " ORDER BY created_at DESC,id",
                (rs,n) -> new Snapshot(rs.getString(1),rs.getString(2),rs.getInt(3),rs.getObject(4,OffsetDateTime.class)),
                actor.orgId(),actor.id(),draft);
    }

    @PostMapping("/{draft}/snapshots")
    @Transactional
    public Snapshot capture(@PathVariable String draft, @RequestBody Capture capture) {
        var actor = Access.user();
        Access.require("ADMIN", "DESIGNER");
        data.baseline(actor.orgId(), true);
        var row = owned(draft);
        Modeling.checkRevision(row, capture.revision());
        if (!"DRAFT".equals(row.status())) throw error(CONFLICT, "Draft locked");
        var snapshot = new Snapshot(id(), text(capture.title(), "title", 100), row.revision(), now());
        data.jdbc.update("INSERT INTO eam_model_snapshot(id,org_id,author_id,draft_id,revision,title,created_at,payload) VALUES(?,?,?,?,?,?,?,?)",
                snapshot.id(),actor.orgId(),actor.id(),draft,row.revision(),snapshot.title(),snapshot.createdAt(),data.encode(row.view()));
        data.audit(actor,"MODEL_SNAPSHOT_CREATED","DRAFT",draft,snapshot);
        return snapshot;
    }

    @GetMapping("/{draft}/snapshots/{snapshot}")
    Modeling.Draft preview(@PathVariable String draft, @PathVariable String snapshot) {
        owned(draft);
        var actor = Access.user();
        return one(data.jdbc.query("SELECT payload" + SCOPE + " AND id=?", (rs,n) -> data.decode(rs.getString(1), Modeling.Draft.class),
                actor.orgId(),actor.id(),draft,resourceId(snapshot,"snapshot")),"Snapshot");
    }

    @PostMapping("/{draft}/snapshots/{snapshot}/restore")
    @Transactional
    public Modeling.Draft restore(@PathVariable String draft, @PathVariable String snapshot, @RequestBody Capture request) {
        var saved = preview(draft,snapshot);
        var actor = Access.user();
        var links = saved.relations().stream().map(r -> new Modeling.EditRelation(null,r.targetId(),r.type(),r.relationKey(),
                r.sourceRelationId(),r.name(),r.rawType(),r.metadataJson())).toList();
        var result = modeling.edit(actor,draft,new Modeling.EditDraft(request.revision(),saved.name(),saved.attributes(),links,false));
        data.audit(actor,"MODEL_SNAPSHOT_RESTORED","DRAFT",draft,Map.of("snapshot",snapshot,"revision",result.revision()));
        return result;
    }

    @DeleteMapping("/{draft}/snapshots/{snapshot}")
    @ResponseStatus(NO_CONTENT)
    @Transactional
    public void remove(@PathVariable String draft, @PathVariable String snapshot) {
        owned(draft);
        var actor = Access.user();
        if (data.jdbc.update("DELETE" + SCOPE + " AND id=?",actor.orgId(),actor.id(),draft,snapshot)!=1)
            throw error(NOT_FOUND,"Snapshot not found");
        data.audit(actor,"MODEL_SNAPSHOT_DELETED","DRAFT",draft,Map.of("snapshot",snapshot));
    }

    @GetMapping("/{draft}/validate")
    ModelRules.Validation validate(@PathVariable String draft, @RequestParam int revision) {
        var row = owned(draft);
        Modeling.checkRevision(row,revision);
        String org = Access.user().orgId();
        return ModelRules.validate(row,data.graph(org,data.baseline(org,false)),null);
    }

    record Selection(String scenario, String level) {}
    @PostMapping("/selection/{asset}")
    @ResponseStatus(NO_CONTENT)
    @Transactional
    public void select(@PathVariable String asset, @RequestBody Selection choice) {
        Access.require("ADMIN", "DESIGNER");
        var actor = Access.user();
        var item = data.currentAsset(actor.orgId(),resourceId(asset,"asset"));
        if (!"TECHNOLOGY".equals(item.domain()) || item.attributes().path("prohibited").asBoolean()
                || item.attributes().path("banReason").asText("").length()>0
                || !List.of("合规","推荐","COMPLIANT","APPROVED").contains(item.attributes().path("complianceLevel").asText()))
            throw error(UNPROCESSABLE_ENTITY,"此资源不可选用");
        String scenario=text(choice.scenario(),"scenario",200), level=text(choice.level(),"level",80);
        var fields=item.attributes();
        var tiers=java.util.stream.Stream.of("systemLevel","applicationLayer","level")
                .map(key -> fields.path(key).asText("")).filter(s -> !s.isBlank()).findFirst().orElse("");
        if (!List.of(tiers.split("[,，、\\s]+" )).contains(level)) throw error(UNPROCESSABLE_ENTITY,"系统层级不匹配");
        var evidence=new StringBuilder(item.name());
        for (String key:List.of("scenario","scope","purpose","tags","description")) evidence.append(' ').append(fields.path(key));
        var checks=data.jdbc.query("SELECT status,data_json FROM eam_operation WHERE org_id=? AND collection='tech-compatibility'",
                (rs,n)->Map.entry(rs.getString(1),data.node(rs.getString(2))),actor.orgId());
        for(var check:checks) {
            var record=check.getValue();
            if (!asset.equals(record.path("componentAssetId").asText())) continue;
            if ("FAILED".equals(check.getKey()) && (!fields.hasNonNull("productVersion") ||
                    fields.path("productVersion").equals(record.path("componentVersion"))))
                throw error(UNPROCESSABLE_ENTITY,"存在失败的兼容预检");
            evidence.append(' ').append(record.path("targetPlatform").asText());
        }
        String searchable=evidence.toString().toLowerCase(java.util.Locale.ROOT);
        if (java.util.Arrays.stream(scenario.toLowerCase(java.util.Locale.ROOT).split("[，、,\\s]+"))
                .noneMatch(term -> !term.isBlank() && searchable.contains(term))) throw error(UNPROCESSABLE_ENTITY,"无匹配场景");
        data.audit(actor,"MODEL_TECH_SELECTED","ASSET",asset,Map.of("version",item.version(),"scenario",scenario,"level",level));
    }
}
