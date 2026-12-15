package com.eam.core;

import static com.eam.core.CoreData.*;

import com.eam.core.CoreData.Asset;
import com.eam.core.CoreData.Edge;
import com.eam.core.Governance.ChangeRow;
import com.eam.core.Governance.Round;
import com.eam.security.Access.CurrentUser;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Repository;

@Repository
class Releases {
    private static final String BASELINES = """
            SELECT b.*, c.id AS change_id, c.project_id,
                CASE WHEN s.current_baseline_id = b.id THEN 'ACTIVE' ELSE 'HISTORICAL' END AS status,
                (SELECT COUNT(*) FROM eam_baseline_member m WHERE m.org_id = b.org_id AND m.baseline_id = b.id) AS asset_count
            FROM eam_baseline b JOIN eam_org_scope s ON s.org_id = b.org_id
            LEFT JOIN eam_change c ON c.org_id = b.org_id AND c.baseline_id = b.id WHERE b.org_id = ?
            """;
    private final CoreData data;
    private final Modeling modeling;

    Releases(CoreData data, Modeling modeling) {
        this.data = data;
        this.modeling = modeling;
    }

    record Baseline(String id, String code, String name, int version, String orgId, String status, String previousId,
                    String changeId, String projectId, int assetCount, OffsetDateTime createdAt, OffsetDateTime publishedAt,
                    List<Asset> assets, List<Edge> edges) {}
    record Job(String id, String type, String status, String changeId, int round, int attempts, String lastError,
               OffsetDateTime createdAt, OffsetDateTime updatedAt) {}

    List<Baseline> baselines(String org) {
        return data.jdbc.query(BASELINES + " ORDER BY b.sequence_number DESC",
                (rs, row) -> baselineRow(rs, List.of(), List.of()), org);
    }

    Baseline baseline(String org, String id) {
        return one(data.jdbc.query(BASELINES + " AND b.id = ?", (rs, row) -> {
            var graph = data.graph(org, id);
            return baselineRow(rs, graph.nodes(), graph.edges());
        }, org, id), "Baseline");
    }

    List<Job> jobs(String org) {
        return data.jdbc.query("""
                SELECT * FROM eam_release_job WHERE org_id = ? ORDER BY created_at DESC, id LIMIT 200
                """, (rs, row) -> new Job(rs.getString("id"), "BASELINE_RELEASE", rs.getString("status"),
                rs.getString("change_id"), rs.getInt("round_number"), rs.getInt("attempts"), rs.getString("last_error"),
                rs.getObject("created_at", OffsetDateTime.class), rs.getObject("updated_at", OffsetDateTime.class)), org);
    }

    void queue(String org, String changeId, int round) {
        var now = now();
        data.jdbc.update("""
                INSERT INTO eam_release_job (id, org_id, change_id, round_number, status, attempts, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'QUEUED', 0, ?, ?)
                """, id(), org, changeId, round, now, now);
    }

    void publish(CurrentUser actor, ChangeRow change, Round round, String currentBaseline) {
        String org = actor.orgId();
        if (round.review() == null || !"APPROVE".equals(round.review().decision())) {
            throw new IllegalStateException("Publication requires a recorded approval");
        }
        if (!Objects.equals(currentBaseline, round.baseBaselineId())) {
            conflict(actor, change, "REFERENCE_BASELINE_CHANGED");
            return;
        }
        if (!ModelRules.projectAllowsChange(data.projectStatus(org, round.projectId()))) {
            conflict(actor, change, "PROJECT_INACTIVE");
            return;
        }
        var snapshot = round.snapshot();
        var prior = round.previousVersion();
        if (prior != null && prior.version() != data.currentAsset(org, snapshot.assetId()).version()) {
            conflict(actor, change, "ASSET_VERSION_CHANGED");
            return;
        }
        data.requireRelationTargets(org, snapshot.assetId(), snapshot.relations());
        var now = now();
        if (prior == null) {
            modeling.requireFreeCode(org, snapshot.domain(), snapshot.code());
            data.jdbc.update("""
                    INSERT INTO eam_asset (id, org_id, domain, asset_type, code, current_version) VALUES (?, ?, ?, ?, ?, ?)
                    """, snapshot.assetId(), org, snapshot.domain(), snapshot.type(), snapshot.code(), snapshot.version());
        }
        data.jdbc.update("""
                INSERT INTO eam_asset_version (org_id, asset_id, version_number, asset_name, status, attributes_json, created_at)
                VALUES (?, ?, ?, ?, 'ACTIVE', ?, ?)
                """, org, snapshot.assetId(), snapshot.version(), snapshot.name(), data.encode(snapshot.attributes()), now);
        for (var relation : snapshot.relations()) {
            String key = relation.relationKey() == null || relation.relationKey().isBlank()
                    ? relation.type().toLowerCase(java.util.Locale.ROOT) : relation.relationKey();
            data.jdbc.update("""
                    INSERT INTO eam_relation_version (id, org_id, source_id, source_version, target_id, relation_type,
                        relation_key, source_relation_id, relation_name, raw_type, metadata_json)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, id(), org, snapshot.assetId(), snapshot.version(), relation.targetId(), relation.type(),
                    key, relation.sourceRelationId(), relation.name(), relation.rawType(), relation.metadataJson());
        }
        if (prior != null) {
            data.jdbc.update("UPDATE eam_asset SET current_version = ? WHERE org_id = ? AND id = ?",
                    snapshot.version(), org, snapshot.assetId());
        }
        String baseline = id();
        int sequence = currentBaseline == null ? 1 : 1 + data.jdbc.queryForObject("""
                SELECT sequence_number FROM eam_baseline WHERE org_id = ? AND id = ?
                """, Integer.class, org, currentBaseline);
        data.jdbc.update("""
                INSERT INTO eam_baseline (id, org_id, sequence_number, previous_id, created_at) VALUES (?, ?, ?, ?, ?)
                """, baseline, org, sequence, currentBaseline, now);
        data.jdbc.update("""
                INSERT INTO eam_baseline_member (org_id, baseline_id, asset_id, version_number)
                SELECT org_id, ?, asset_id, version_number FROM eam_baseline_member
                WHERE org_id = ? AND baseline_id = ? AND asset_id <> ?
                """, baseline, org, currentBaseline, snapshot.assetId());
        data.jdbc.update("""
                INSERT INTO eam_baseline_member (org_id, baseline_id, asset_id, version_number) VALUES (?, ?, ?, ?)
                """, org, baseline, snapshot.assetId(), snapshot.version());
        // ER模型扩展成员属于统一基线，普通发布必须无损继承。
        data.jdbc.update("""
                INSERT INTO eam_er_baseline_member (org_id, baseline_id, object_kind, object_id, version_no)
                SELECT org_id, ?, object_kind, object_id, version_no FROM eam_er_baseline_member
                WHERE org_id = ? AND baseline_id = ?
                """, baseline, org, currentBaseline);
        data.jdbc.update("UPDATE eam_org_scope SET current_baseline_id = ? WHERE org_id = ?", baseline, org);
        data.jdbc.update("UPDATE eam_change SET status = 'RELEASED', baseline_id = ? WHERE org_id = ? AND id = ?",
                baseline, org, change.id());
        modeling.setStatus(org, change.draftId(), "RELEASED");
        setJob(org, change, "SUCCEEDED", null);
        var payload = new LinkedHashMap<String, Object>();
        payload.put("changeId", change.id());
        payload.put("round", round.round());
        payload.put("baselineId", baseline);
        payload.put("assetId", snapshot.assetId());
        payload.put("version", snapshot.version());
        if (change.projectId() != null) {
            payload.put("projectId", change.projectId());
        }
        data.audit(actor, "BASELINE_PUBLISHED", "BASELINE", baseline, payload);
        data.outbox(org, "BaselinePublished", change.id(), round.round(), payload);
    }

    void fail(CurrentUser actor, ChangeRow change) {
        String org = actor.orgId();
        data.jdbc.update("UPDATE eam_change SET status = 'RELEASE_FAILED' WHERE org_id = ? AND id = ?", org, change.id());
        setJob(org, change, "FAILED", "Publication transaction failed");
        data.audit(actor, "RELEASE_FAILED", "CHANGE", change.id(), Map.of("round", change.round()));
    }

    private void conflict(CurrentUser actor, ChangeRow change, String reason) {
        String org = actor.orgId();
        data.jdbc.update("UPDATE eam_change SET status = 'RESUBMISSION_REQUIRED' WHERE org_id = ? AND id = ?", org, change.id());
        modeling.setStatus(org, change.draftId(), "DRAFT");
        setJob(org, change, "SUPERSEDED", reason);
        data.audit(actor, "RELEASE_CONFLICT", "CHANGE", change.id(), Map.of("round", change.round(), "reason", reason));
    }

    private void setJob(String org, ChangeRow change, String jobStatus, String error) {
        int updated = data.jdbc.update("""
                UPDATE eam_release_job SET status = ?, attempts = attempts + 1, last_error = ?, updated_at = ?
                WHERE org_id = ? AND change_id = ? AND round_number = ?
                """, jobStatus, error, now(), org, change.id(), change.round());
        if (updated != 1) {
            throw new IllegalStateException("Publication job is missing");
        }
    }

    private Baseline baselineRow(ResultSet rs, List<Asset> assets, List<Edge> edges) throws SQLException {
        int version = rs.getInt("sequence_number");
        var date = rs.getObject("created_at", OffsetDateTime.class);
        return new Baseline(rs.getString("id"), "BL-" + version, "Baseline " + version, version, rs.getString("org_id"),
                rs.getString("status"), rs.getString("previous_id"), rs.getString("change_id"), rs.getString("project_id"),
                rs.getInt("asset_count"), date, date, assets, edges);
    }
}
