package com.eam.catalog;

import static com.eam.catalog.CatalogDefinitions.*;
import static com.eam.catalog.CatalogValidation.*;
import static com.eam.catalog.CatalogValidation.Kind.*;

import com.eam.catalog.CatalogStore.Item;
import com.eam.security.Access;
import com.eam.support.AttachmentController;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/project-details")
public class ProjectDetailsController {
    private final JdbcTemplate db;
    private final CatalogService catalog;
    private final CatalogStore store;
    private final AttachmentController files;
    private final ObjectMapper json;

    ProjectDetailsController(JdbcTemplate db, CatalogService catalog, CatalogStore store,
                             AttachmentController files, ObjectMapper json) {
        this.db = db;
        this.catalog = catalog;
        this.store = store;
        this.files = files;
        this.json = json;
    }

    record Entry(long id, String projectId, long revision, String kind, JsonNode data, String actor, OffsetDateTime at) {}
    record Decision(String projectId, String action, String comment, String actor, OffsetDateTime at) {}
    record Event(String projectId, String collection, String recordId, String action, OffsetDateTime at, JsonNode snapshot) {}
    record Ledger(List<Entry> entries, List<Decision> decisions, List<Event> events) {}

    @GetMapping
    Ledger ledger() {
        var org = Access.user().orgId();
        var entries = db.query("SELECT * FROM eam_project_detail WHERE org_id=? ORDER BY id DESC",
                (rs, i) -> new Entry(rs.getLong("id"), rs.getString("project_id"), rs.getLong("project_revision"),
                        rs.getString("kind"), parse(rs.getString("payload_json")), rs.getString("actor_name"),
                        rs.getObject("recorded_at", OffsetDateTime.class)), org);
        var decisions = db.query("""
                SELECT record_id,action,comment_text,actor_name,occurred_at FROM eam_catalog_audit
                WHERE org_id=? AND collection='projects' ORDER BY id DESC
                """, (rs, i) -> new Decision(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getObject(5, OffsetDateTime.class)), org);
        var events = db.query("""
                SELECT o.project_id,a.collection,a.record_id,a.action,a.occurred_at,a.after_json
                FROM eam_catalog_audit a JOIN eam_operation o ON o.org_id=a.org_id AND o.id=a.record_id AND o.collection=a.collection
                WHERE a.org_id=? AND o.project_id IS NOT NULL AND a.collection IN ('risks','project-closeouts','project-gates')
                ORDER BY a.id DESC
                """, (rs, i) -> new Event(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getObject(5, OffsetDateTime.class), parse(rs.getString(6))), org);
        return new Ledger(entries, decisions, events);
    }

    private JsonNode parse(String value) {
        try { return json.readTree(value); }
        catch (JsonProcessingException e) { throw new IllegalStateException(e); }
    }

    private void record(Item project, String kind, JsonNode payload) {
        var actor = Access.user();
        db.update("""
                INSERT INTO eam_project_detail(org_id,project_id,project_revision,kind,payload_json,actor_name,actor_id,recorded_at)
                VALUES(?,?,?,?,?,?,?,?)
                """, actor.orgId(), project.id(), project.revision(), kind, payload.toString(), actor.displayName(),
                actor.id(), OffsetDateTime.now());
    }

    private ObjectNode profile(String project) {
        var rows = db.queryForList("""
                SELECT payload_json FROM eam_project_detail WHERE org_id=? AND project_id=? AND kind='PROFILE'
                ORDER BY id DESC LIMIT 1
                """, String.class, Access.user().orgId(), project);
        return rows.isEmpty() ? json.createObjectNode() : (ObjectNode) parse(rows.get(0));
    }

    @PostMapping
    @Transactional
    public Item save(@RequestBody ObjectNode request) {
        Access.require("ADMIN", "DESIGNER");
        var project = request.has("id") ? catalog.patch(PROJECT, id(request.get("id"), "id"), request.get("project"))
                : catalog.create(PROJECT, request.get("project"));
        var data = object(request.get("profile"), "profile").deepCopy();
        var plan = data.remove("plan");
        var rules = data.remove("rules");
        if (rules == null) rules = json.createArrayNode();
        if (!rules.isArray() || rules.size() > 100) throw invalid("检查规则格式有误");
        for (var rule : rules) {
            fields(object(rule, "rule"), List.of(choice("category", "数据标准", "接口规范", "技术栈", "网络安全", "信创适配"),
                    field("basis", TEXT), field("attribute", TEXT), field("expected", TEXT),
                    choice("severity", "HIGH", "MEDIUM", "LOW"), number("index", INTEGER, 0, 99)), "rule");
            if (plan == null || rule.path("index").asInt() >= plan.size()) throw invalid("检查对象不存在");
        }
        fields(data, List.of(choice("type", "新建", "升级改造", "系统迁移", "信创适配", "接口建设", "老旧系统下线"),
                optional("sector", TEXT), optional("manager", TEXT), optional("approvalDate", DATE),
                optional("budget", TEXT), optional("risk", TEXT), optional("approvalFile", ID),
                optionalNumber("allowance", INTEGER, 0, 100000)), "profile");
        if (data.has("budget") && !data.get("budget").asText().matches("[0-9]{1,16}(\\.[0-9]{1,2})?")) throw invalid("预算须为非负金额，最多两位小数");
        if (data.has("approvalFile") && !data.get("approvalFile").equals(profile(project.id()).get("approvalFile"))) {
            files.get(data.get("approvalFile").asText());
        }
        if (plan == null || !plan.isArray() || plan.size() > 100) throw invalid("建设清单格式有误");
        var seen = new HashSet<String>();
        for (var row : plan) {
            fields(object(row, "plan"), List.of(choice("kind", "应用", "数据库", "对外接口", "基础设施"),
                    field("name", TEXT), optional("assetId", ID), optional("domain", TEXT)), "plan");
            if (row.has("assetId")) {
                var asset = row.get("assetId").asText();
                if (!seen.add(asset)) throw invalid("计划资产重复");
                var versions = db.queryForList("SELECT current_version FROM eam_asset WHERE org_id=? AND id=?",
                        Integer.class, Access.user().orgId(), asset);
                if (versions.isEmpty()) throw missing("计划资产不存在");
                ((ObjectNode) row).put("version", versions.get(0));
            }
        }
        data.set("plan", plan);
        data.set("rules", rules);
        record(project, "PROFILE", data);
        return project;
    }

    @PostMapping("/{projectId}/files")
    @Transactional
    public void attach(@PathVariable String projectId, @RequestBody ObjectNode request) {
        Access.require("ADMIN", "DESIGNER");
        var project = store.get(Access.user().orgId(), PROJECTS, projectId, true).item();
        if (Set.of("CLOSED", "TERMINATED", "PAUSED").contains(project.status())) throw conflict("项目不可修改");
        fields(request, List.of(field("fileId", ID), field("title", TEXT)), "file");
        files.get(request.path("fileId").asText());
        request.put("stage", project.status());
        record(project, "FILE", request);
    }

    // Count changed assets outside the approved scope, not repeated submissions of the same asset.
    private ObjectNode deviation(String project, ObjectNode profile) {
        var planned = new HashSet<String>();
        var names = new HashSet<String>();
        for (var row : profile.path("plan")) {
            if (row.has("assetId")) planned.add(row.path("assetId").asText());
            else names.add(row.path("name").asText().strip());
        }
        var changes = db.queryForList("""
                SELECT r.snapshot_json FROM eam_change_round r JOIN eam_change c
                ON c.org_id=r.org_id AND c.id=r.change_id AND c.current_round=r.round_number
                WHERE c.org_id=? AND c.project_id=? ORDER BY c.id
                """, String.class, Access.user().orgId(), project);
        var extra = new TreeMap<String, String>();
        for (String raw : changes) {
            var asset = parse(raw);
            String id = asset.path("assetId").asText(), name = asset.path("name").asText();
            if (!planned.contains(id) && !names.contains(name.strip())) extra.put(id, name);
        }
        var result = json.createObjectNode();
        result.set("extra", json.valueToTree(extra));
        if (profile.has("allowance") && !profile.path("plan").isEmpty()) {
            int allowance = profile.path("allowance").asInt();
            result.put("allowance", allowance).put("major", extra.size() > allowance);
        }
        return result;
    }

    @GetMapping("/{projectId}/checks")
    ObjectNode checks(@PathVariable String projectId) {
        var project = catalog.item(PROJECT, projectId);
        var data = profile(projectId);
        var result = deviation(projectId, data);
        var warnings = result.putArray("warnings");
        var names = new HashSet<String>();
        for (var row : data.path("plan")) {
            String name = row.path("name").asText().strip();
            if (!names.add(name) || !db.queryForList("""
                    SELECT a.id FROM eam_asset a JOIN eam_asset_version v ON a.org_id=v.org_id
                    AND a.id=v.asset_id AND a.current_version=v.version_number
                    WHERE a.org_id=? AND a.id<>? AND LOWER(v.asset_name)=LOWER(?)
                    """, String.class, Access.user().orgId(), row.path("assetId").asText(), name).isEmpty()) {
                warnings.add(name + " · 存在同名建设项或资产，请核对重复建设风险");
            }
            if (row.has("domain") && project.data().has("businessDomain") && !row.get("domain").equals(project.data().get("businessDomain"))) {
                warnings.add(name + " · 跨业务域，请复核集成边界");
            }
        }
        if (data.path("plan").isEmpty()) warnings.add("缺少计划建设清单，无法比对建设范围");
        var risks = db.queryForList("""
                SELECT id FROM eam_operation WHERE org_id=? AND project_id=? AND collection='risks' ORDER BY id
                """, String.class, Access.user().orgId(), projectId);
        var items = result.putArray("risks");
        for (var risk : risks) items.add(json.valueToTree(store.get(Access.user().orgId(), RISKS, risk, false).item()));
        var outcomes = result.putArray("outcomes");
        boolean blocked = store.hasBlockingRisks(Access.user().orgId(), projectId);
        for (var rule : data.path("rules")) {
            var row = data.path("plan").path(rule.path("index").asInt());
            var outcome = outcomes.addObject();
            outcome.setAll((ObjectNode) rule);
            outcome.put("name", row.path("name").asText());
            var matches = db.query("""
                    SELECT v.asset_id,v.version_number,v.attributes_json FROM eam_org_scope s
                    JOIN eam_baseline_member m ON s.org_id=m.org_id AND s.current_baseline_id=m.baseline_id
                    JOIN eam_asset_version v ON v.org_id=m.org_id AND m.asset_id=v.asset_id AND v.version_number=m.version_number
                    WHERE s.org_id=? AND (v.asset_id=? OR (?='' AND v.asset_name=?))
                    """, (rs, index) -> {
                        var value = json.createObjectNode();
                        value.put("assetId", rs.getString(1)).put("version", rs.getInt(2));
                        var actual = parse(rs.getString(3)).path(rule.path("attribute").asText());
                        if (actual.isValueNode() && !actual.isNull()) value.put("actual", actual.asText());
                        return value;
                    }, Access.user().orgId(), row.path("assetId").asText(), row.path("assetId").asText(), row.path("name").asText());
            if (matches.size() == 1) outcome.setAll(matches.get(0));
            String status = !outcome.has("actual") ? "待核验" : outcome.get("actual").equals(rule.get("expected")) ? "符合" : "不符合";
            outcome.put("status", status);
            if (!status.equals("符合") && rule.path("severity").asText().equals("HIGH")) blocked = true;
        }
        result.put("blocked", blocked);
        result.put("revision", project.revision());
        return result;
    }

    @PostMapping("/{projectId}/filings")
    @Transactional
    public void file(@PathVariable String projectId, @RequestBody ObjectNode body) {
        Access.require("ADMIN", "DESIGNER");
        var project = store.get(Access.user().orgId(), PROJECTS, projectId, true).item();
        var delta = deviation(projectId, profile(projectId));
        if (!project.status().equals("IMPLEMENTING") || !delta.path("major").asBoolean()) throw conflict("当前无可备案重大偏差");
        delta.put("reason", text(body.get("reason"), "reason", 2000, false));
        record(project, "FILING", delta);
    }

    // Route detected defects through the same risk workflow used by every project approval endpoint.
    private void registerFindings(Item project, ObjectNode report) {
        var open = new HashSet<String>();
        for (var item : report.path("risks")) {
            if (!item.path("status").asText().equals("CLOSED")) open.add(item.path("data").path("sourceRef").asText());
        }
        int index = 0;
        for (var outcome : report.path("outcomes")) {
            String ref = "project-check:" + project.id() + ":" + index++;
            if (outcome.path("status").asText().equals("符合") || open.contains(ref)) continue;
            var risk = json.createObjectNode();
            risk.put("code", "CHECK-" + UUID.randomUUID());
            String name = outcome.path("category").asText() + " · " + outcome.path("name").asText();
            risk.put("name", name.substring(0, Math.min(name.length(), 200)));
            risk.put("description", outcome.path("basis").asText() + " · " + outcome.path("status").asText());
            var data = risk.putObject("data");
            data.put("projectId", project.id()).put("sourceRef", ref).put("riskType", "COMPLIANCE")
                    .put("severity", outcome.path("severity").asText()).put("owner", Access.user().displayName());
            if (outcome.has("assetId")) data.set("assetId", outcome.get("assetId"));
            catalog.create(CatalogDefinitions.get(RISKS), risk);
        }
    }

    @PostMapping("/{projectId}/actions")
    @Transactional
    public Item action(@PathVariable String projectId, @RequestBody ObjectNode request) {
        var before = store.get(Access.user().orgId(), PROJECTS, projectId, true).item();
        String action = text(request.get("action"), "action", 48, false).toLowerCase(Locale.ROOT).replace('-', '_');
        var assessment = request.remove("assessment");
        var project = catalog.action(PROJECT, projectId, request, null);
        if (Set.of("submit_pre_review", "submit_go_live", "approve_pre_review", "approve_go_live", "return_pre_review", "return_go_live", "go_live").contains(action)) {
            var report = checks(projectId);
            if (action.equals("submit_go_live")) {
                registerFindings(project, report);
                report = checks(projectId);
            }
            if ((action.equals("approve_go_live") || action.equals("go_live")) && report.path("blocked").asBoolean()) {
                throw conflict("高风险或高风险规则尚未复核通过");
            }
            report.put("stage", before.status());
            report.put("decision", action);
            report.set("comment", request.path("comment"));
            if (action.startsWith("approve")) {
                var gate = catalog.item(CatalogDefinitions.get(GATES), project.data().path("approvedEvidenceId").asText());
                report.set("gate", json.valueToTree(gate));
                if (assessment != null) {
                    fields(object(assessment, "assessment"), List.of(choice("duplicate", "是", "否", "待核验"),
                            choice("roadmap", "是", "否", "待核验"), field("basis", TEXT)), "assessment");
                    report.set("assessment", assessment);
                }
            }
            record(project, "REPORT", report);
        }
        if (action.equals("closeout")) {
            var archive = catalog.item(CatalogDefinitions.get(CLOSEOUTS), project.data().path("closeoutId").asText());
            record(project, "ARCHIVE", json.valueToTree(archive));
        }
        return project;
    }
}
