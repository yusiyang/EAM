package com.eam.core;

import static com.eam.core.CoreData.*;
import static org.springframework.http.HttpStatus.*;

import com.eam.core.CoreData.Asset;
import com.eam.core.CoreData.Relation;
import com.eam.security.Access.CurrentUser;
import com.fasterxml.jackson.databind.JsonNode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class Modeling {
    private final CoreData data;
    private final RelationTypes relationTypes;

    Modeling(CoreData data, RelationTypes relationTypes) {
        this.data = data;
        this.relationTypes = relationTypes;
    }

    record NewDraft(String assetId, String domain, String type, String code, String name, JsonNode attributes,
                    Integer restoreVersion) {}
    record EditDraft(Integer revision, String name, JsonNode attributes, List<EditRelation> relations, Boolean rebase) {}
    record EditRelation(String sourceId, String targetId, String type, String relationKey, String sourceRelationId,
                        String name, String rawType, String metadataJson) {
        EditRelation(String sourceId, String targetId, String type) {
            this(sourceId, targetId, type, null, null, null, null, null);
        }
    }
    record Draft(String id, String assetId, int revision, String domain, String type, String code, String name,
                 JsonNode attributes, String status, List<Relation> relations, String baseBaselineId, Integer baseVersion,
                 OffsetDateTime updatedAt) {}
    record WorkingDraft(Draft draft, boolean created) {}
    record DraftRow(String id, String assetId, String authorId, Integer baseVersion, String baseBaselineId,
                    int revision, String domain, String type, String code, String name, JsonNode attributes,
                    List<Relation> relations, String status, OffsetDateTime updatedAt) {
        Draft view() {
            return new Draft(id, baseVersion == null ? null : assetId, revision, domain, type, code, name, attributes,
                    status, relations, baseBaselineId, baseVersion, updatedAt);
        }
    }

    List<Asset> assets(String org, String filter) {
        return data.assets(org, data.baseline(org, false), filter == null ? "" : domain(filter));
    }

    List<Draft> drafts(CurrentUser actor) {
        return data.jdbc.query("""
                SELECT * FROM eam_draft WHERE org_id = ? AND author_id = ? ORDER BY updated_at DESC, id
                """, this::draftRow, actor.orgId(), actor.id()).stream().map(DraftRow::view).toList();
    }

    @Transactional
    public WorkingDraft workingDraft(CurrentUser actor, String assetId) {
        String org = actor.orgId();
        String baseline = data.baseline(org, true);
        requireBaselineAsset(org, baseline, assetId);
        List<DraftRow> existing = data.jdbc.query("""
                SELECT * FROM eam_draft
                WHERE org_id = ? AND author_id = ? AND asset_id = ? AND status = 'DRAFT'
                ORDER BY updated_at DESC, id
                """, this::draftRow, org, actor.id(), assetId);
        if (!existing.isEmpty()) return new WorkingDraft(existing.get(0).view(), false);
        Draft created = create(actor, new NewDraft(assetId, null, null, null, null, null, null));
        return new WorkingDraft(created, true);
    }

    @Transactional
    public Draft create(CurrentUser actor, NewDraft request) {
        String org = actor.orgId();
        String baseline = data.baseline(org, true);
        Asset current = request.assetId() == null ? null : data.currentAsset(org, resourceId(request.assetId(), "assetId"));
        if (request.restoreVersion() != null && (current == null || request.restoreVersion() < 1)) {
            throw error(BAD_REQUEST, "A valid historical version and assetId are required for restoration");
        }
        CoreData.Version source = current == null ? null : data.version(org, current.id(),
                request.restoreVersion() == null ? current.version() : request.restoreVersion());
        String assetId = current == null ? id() : current.id();
        String domain = current == null ? domain(request.domain()) : current.domain();
        String type = current == null ? text(request.type(), "type", 80) : current.type();
        String code = current == null ? code(request.code()) : current.code();
        if (current == null) {
            requireFreeCode(org, domain, code);
        } else if ((request.domain() != null && !current.domain().equals(request.domain()))
                || (request.type() != null && !current.type().equals(request.type()))
                || (request.code() != null && !current.code().equals(code(request.code())))) {
            throw error(BAD_REQUEST, "Domain, type and code cannot change on an existing asset");
        }
        String name = request.name() == null && source != null ? source.asset().name() : text(request.name(), "name", 200);
        JsonNode attrs = request.attributes() == null && source != null ? source.asset().attributes()
                : data.attributes(request.attributes());
        var relations = source == null ? List.<Relation>of() : source.relations();
        data.requireRelationTargets(org, assetId, relations);
        relationTypes.validateAll(org, baseline, assetId, type, relations, relationKeys(relations));
        String draftId = id();
        data.jdbc.update("""
                INSERT INTO eam_draft (id, org_id, author_id, asset_id, base_version, base_baseline_id, revision, domain,
                    asset_type, code, asset_name, attributes_json, relations_json, status, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, 1, ?, ?, ?, ?, ?, ?, 'DRAFT', ?)
                """, draftId, org, actor.id(), assetId, current == null ? null : current.version(), baseline,
                domain, type, code, name, data.encode(attrs), data.encode(relations), now());
        data.audit(actor, request.restoreVersion() == null ? "DRAFT_CREATED" : "RESTORE_DRAFT_CREATED", "DRAFT", draftId,
                java.util.Map.of("assetId", assetId, "type", type, "name", name, "revision", 1));
        return ownedDraft(actor, draftId).view();
    }

    @Transactional
    public Draft edit(CurrentUser actor, String id, EditDraft request) {
        String org = actor.orgId();
        String currentBaseline = data.baseline(org, true);
        DraftRow draft = ownedDraft(actor, id);
        checkRevision(draft, request.revision());
        if (!"DRAFT".equals(draft.status())) {
            throw error(CONFLICT, "Submitted drafts can be edited after return or a release conflict");
        }
        var name = request.name() == null ? draft.name() : text(request.name(), "name", 200);
        var attrs = request.attributes() == null ? draft.attributes() : data.attributes(request.attributes());
        var relations = request.relations() == null ? draft.relations() : validateRelations(draft, request.relations());
        data.requireRelationTargets(org, draft.assetId(), relations);
        relationTypes.validateAll(org, currentBaseline, draft.assetId(), draft.type(), relations,
                draft.baseVersion() == null ? Set.of()
                        : relationKeys(data.version(org, draft.assetId(), draft.baseVersion()).relations()));
        Integer baseVersion = draft.baseVersion();
        String referenceBaseline = draft.baseBaselineId();
        if (Boolean.TRUE.equals(request.rebase())) {
            if (baseVersion != null) {
                baseVersion = data.currentAsset(org, draft.assetId()).version();
            } else {
                requireFreeCode(org, draft.domain(), draft.code());
            }
            referenceBaseline = currentBaseline;
        }
        data.jdbc.update("""
                UPDATE eam_draft SET asset_name = ?, attributes_json = ?, relations_json = ?, base_version = ?,
                    base_baseline_id = ?, revision = revision + 1, updated_at = ? WHERE org_id = ? AND id = ?
                """, name, data.encode(attrs), data.encode(relations), baseVersion, referenceBaseline, now(), org, id);
        data.audit(actor, "DRAFT_EDITED", "DRAFT", id, java.util.Map.of("assetId", draft.assetId(),
                "before", java.util.Map.of("name", draft.name(), "revision", draft.revision(), "relations", draft.relations().size()),
                "after", java.util.Map.of("name", name, "revision", draft.revision() + 1, "relations", relations.size())));
        return ownedDraft(actor, id).view();
    }

    DraftRow ownedDraft(CurrentUser actor, String id) {
        return one(data.jdbc.query("SELECT * FROM eam_draft WHERE org_id = ? AND id = ? AND author_id = ?",
                this::draftRow, actor.orgId(), id, actor.id()), "Draft");
    }

    void requireFreeCode(String org, String domain, String code) {
        if (Boolean.TRUE.equals(data.jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM eam_asset WHERE org_id = ? AND domain = ? AND code = ?)
                """, Boolean.class, org, domain, code))) {
            throw error(CONFLICT, "An asset with this domain and code already exists");
        }
    }

    static void checkRevision(DraftRow draft, Integer revision) {
        if (revision == null || revision < 1) {
            throw error(BAD_REQUEST, "A positive draft revision is required");
        }
        if (draft.revision() != revision) {
            var ex = error(PRECONDITION_FAILED, "Draft revision has changed");
            ex.getBody().setProperty("currentRevision", draft.revision());
            throw ex;
        }
    }

    void setStatus(String org, String draftId, String status) {
        data.jdbc.update("UPDATE eam_draft SET status = ?, updated_at = ? WHERE org_id = ? AND id = ?",
                status, now(), org, draftId);
    }

    private DraftRow draftRow(ResultSet rs, int row) throws SQLException {
        return new DraftRow(rs.getString("id"), rs.getString("asset_id"), rs.getString("author_id"),
                rs.getObject("base_version", Integer.class), rs.getString("base_baseline_id"), rs.getInt("revision"),
                rs.getString("domain"), rs.getString("asset_type"), rs.getString("code"), rs.getString("asset_name"),
                data.node(rs.getString("attributes_json")), List.of(data.decode(rs.getString("relations_json"), Relation[].class)),
                rs.getString("status"), rs.getObject("updated_at", OffsetDateTime.class));
    }

    private List<Relation> validateRelations(DraftRow draft, List<EditRelation> requested) {
        if (requested.size() > 5000) {
            throw error(BAD_REQUEST, "At most 5000 outgoing relations are allowed per asset");
        }
        var unique = new LinkedHashSet<String>();
        var result = new ArrayList<Relation>();
        for (EditRelation relation : requested) {
            if (relation == null || (relation.sourceId() != null && !Objects.equals(draft.assetId(), relation.sourceId()))) {
                throw error(BAD_REQUEST, "Relations must originate at the draft asset");
            }
            var type = text(relation.type(), "relation type", 80).toUpperCase(java.util.Locale.ROOT);
            var key = relation.relationKey() == null || relation.relationKey().isBlank()
                    ? type.toLowerCase(java.util.Locale.ROOT) : text(relation.relationKey(), "relation key", 120);
            var value = new Relation(resourceId(relation.targetId(), "targetId"), type, key,
                    relation.sourceRelationId() == null ? null : text(relation.sourceRelationId(), "sourceRelationId", 120),
                    relation.name() == null ? null : text(relation.name(), "relation name", 400),
                    relation.rawType() == null ? null : text(relation.rawType(), "rawType", 200),
                    relation.metadataJson());
            if (!unique.add(key + "|" + value.targetId() + "|" + type)) {
                throw error(UNPROCESSABLE_ENTITY, "Duplicate relation");
            }
            result.add(value);
        }
        return result;
    }

    private Set<String> relationKeys(List<Relation> relations) {
        Set<String> keys = new HashSet<>();
        for (Relation relation : relations) keys.add(RelationTypes.identity(relation));
        return keys;
    }

    boolean requireBaselineAsset(String org, String baseline, String assetId) {
        if (baseline == null || !Boolean.TRUE.equals(data.jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM eam_baseline_member WHERE org_id = ? AND baseline_id = ? AND asset_id = ?)
                """, Boolean.class, org, baseline, assetId))) {
            throw error(UNPROCESSABLE_ENTITY, "资产不在当前基线：" + assetId);
        }
        return true;
    }
}
