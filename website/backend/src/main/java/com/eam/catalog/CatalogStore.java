package com.eam.catalog;

import static com.eam.catalog.CatalogDefinitions.*;
import static com.eam.catalog.CatalogValidation.*;

import com.eam.security.Access.CurrentUser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class CatalogStore {
    record Item(String id, String code, String name, String status, String description, ObjectNode data,
                long revision, Instant updatedAt) {}

    record Stored(Item item, String orgId, String projectId, String riskId, Instant nextRunAt) {}

    record Audit(long id, String actorId, String actorName, String action, String comment, JsonNode evidence,
                 JsonNode before, JsonNode after, long revision, Instant occurredAt) {}

    record Job(String id, String scheduleId, long scheduleRevision, String triggerType, String dispatchKey,
               String status, JsonNode schedule, Instant scheduledFor, Instant createdAt) {}

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;
    private final ObjectMapper json;

    CatalogStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.namedJdbc = new NamedParameterJdbcTemplate(jdbc);
        this.json = json;
    }

    List<Item> list(String orgId, String collection, int limit, int offset) {
        if (PROJECTS.equals(collection)) {
            return jdbc.query("""
                    SELECT * FROM eam_project WHERE org_id = ? ORDER BY updated_at DESC, id LIMIT ? OFFSET ?
                    """, (rs, row) -> item(rs), orgId, limit, offset);
        }
        return jdbc.query("""
                SELECT * FROM eam_operation WHERE org_id = ? AND collection = ?
                ORDER BY updated_at DESC, id LIMIT ? OFFSET ?
                """, (rs, row) -> item(rs), orgId, collection, limit, offset);
    }

    Stored get(String orgId, String collection, String id, boolean lock) {
        String lockClause = lock ? " FOR UPDATE" : "";
        List<Stored> rows;
        if (PROJECTS.equals(collection)) {
            rows = jdbc.query("SELECT * FROM eam_project WHERE org_id = ? AND id = ?" + lockClause,
                    (rs, row) -> new Stored(item(rs), orgId, null, null, null), orgId, id);
        } else {
            rows = jdbc.query("SELECT * FROM eam_operation WHERE org_id = ? AND collection = ? AND id = ?" + lockClause,
                    (rs, row) -> operation(rs), orgId, collection, id);
        }
        return rows.stream().findFirst().orElseThrow(() -> missing("Record not found"));
    }

    void insert(String collection, Stored record) {
        Item item = record.item();
        try {
            if (PROJECTS.equals(collection)) {
                jdbc.update("""
                        INSERT INTO eam_project (id, org_id, code, name, status, description, data_json,
                            source_system, source_id, revision, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, item.id(), record.orgId(), item.code(), item.name(), item.status(), item.description(),
                        item.data().toString(), string(item.data(), "sourceSystem"), string(item.data(), "sourceId"),
                        item.revision(), timestamp(item.updatedAt()));
            } else {
                jdbc.update("""
                        INSERT INTO eam_operation (id, org_id, collection, code, name, status, description,
                            data_json, project_id, risk_id, risk_severity, next_run_at, revision, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, item.id(), record.orgId(), collection, item.code(), item.name(), item.status(),
                        item.description(), item.data().toString(), record.projectId(), record.riskId(),
                        riskSeverity(collection, item), timestamp(record.nextRunAt()), item.revision(), timestamp(item.updatedAt()));
            }
        } catch (DuplicateKeyException ex) {
            throw conflict("Code or external source is already registered in this organization");
        }
    }

    void update(String collection, Stored record, long previousRevision) {
        Item item = record.item();
        int changed;
        try {
            if (PROJECTS.equals(collection)) {
                changed = jdbc.update("""
                        UPDATE eam_project SET name = ?, status = ?, description = ?, data_json = ?, source_system = ?,
                            source_id = ?, revision = ?, updated_at = ?
                        WHERE org_id = ? AND id = ? AND revision = ?
                        """, item.name(), item.status(), item.description(), item.data().toString(),
                        string(item.data(), "sourceSystem"), string(item.data(), "sourceId"), item.revision(),
                        timestamp(item.updatedAt()), record.orgId(), item.id(), previousRevision);
            } else {
                changed = jdbc.update("""
                        UPDATE eam_operation SET name = ?, status = ?, description = ?, data_json = ?, risk_severity = ?,
                            next_run_at = ?, revision = ?, updated_at = ?
                        WHERE org_id = ? AND collection = ? AND id = ? AND revision = ?
                        """, item.name(), item.status(), item.description(), item.data().toString(), riskSeverity(collection, item),
                        timestamp(record.nextRunAt()), item.revision(), timestamp(item.updatedAt()), record.orgId(),
                        collection, item.id(), previousRevision);
            }
        } catch (DuplicateKeyException ex) {
            throw conflict("External source is already registered in this organization");
        }
        if (changed != 1) {
            throw conflict("Record revision has changed");
        }
    }

    void audit(String orgId, String collection, CurrentUser actor, String action, String comment,
               JsonNode evidence, Item before, Item after, Instant at) {
        jdbc.update("""
                INSERT INTO eam_catalog_audit (org_id, collection, record_id, actor_id, actor_name, action,
                    comment_text, evidence_json, before_json, after_json, revision, occurred_at, client_ip, page_path)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, orgId, collection, after.id(), actor == null ? "system" : actor.id(),
                actor == null ? "Report scheduler" : actor.displayName(), action, comment,
                evidence == null ? null : evidence.toString(), before == null ? null : json.valueToTree(before).toString(),
                json.valueToTree(after).toString(), after.revision(), timestamp(at),
                com.eam.support.AuditContext.ip(), com.eam.support.AuditContext.page());
        if (RISKS.equals(collection) && !"CLOSED".equals(after.status())) {
            boolean high = List.of("HIGH","CRITICAL").contains(after.data().path("severity").asText(""));
            jdbc.update("""
                INSERT INTO eam_inbox(org_id,user_id,message_key,category,title,destination,urgent,occurred_at)
                SELECT org_id,id,?,'RISK',?,?,?,? FROM eam_user WHERE org_id=? AND active=true
                """, "risk:"+after.id()+":"+after.revision(),(high?"高风险 · ":"风险提醒 · ")+after.name(),
                    "/workbench?tab=risks&risk="+after.id(),high,timestamp(at),orgId);
        }
    }

    List<Audit> audit(String orgId, String collection, String id, int limit, int offset) {
        return jdbc.query("""
                SELECT * FROM eam_catalog_audit WHERE org_id = ? AND collection = ? AND record_id = ?
                ORDER BY id DESC LIMIT ? OFFSET ?
                """, (rs, row) -> new Audit(rs.getLong("id"), rs.getString("actor_id"), rs.getString("actor_name"),
                rs.getString("action"), rs.getString("comment_text"), parse(rs.getString("evidence_json")),
                parse(rs.getString("before_json")), parse(rs.getString("after_json")), rs.getLong("revision"),
                instant(rs, "occurred_at")), orgId, collection, id, limit, offset);
    }

    boolean hasBlockingRisks(String orgId, String projectId) {
        return exists("""
                SELECT COUNT(*) FROM eam_operation WHERE org_id = ? AND collection = 'risks' AND project_id = ?
                    AND risk_severity IN ('HIGH', 'CRITICAL') AND status <> 'CLOSED'
                """, orgId, projectId);
    }

    boolean hasOpenRemediations(String orgId, String riskId) {
        return exists("""
                SELECT COUNT(*) FROM eam_operation WHERE org_id = ? AND collection = 'remediations' AND risk_id = ?
                    AND status <> 'CLOSED'
                """, orgId, riskId);
    }

    boolean assetExists(String orgId, String assetId) {
        return exists("SELECT COUNT(*) FROM eam_asset WHERE org_id = ? AND id = ?", orgId, assetId);
    }

    boolean baselineExists(String orgId, String baselineId) {
        return exists("SELECT COUNT(*) FROM eam_baseline WHERE org_id = ? AND id = ?", orgId, baselineId);
    }

    boolean baselineContains(String orgId, String baselineId, String assetId, int version) {
        return exists("""
                SELECT COUNT(*) FROM eam_baseline_member
                WHERE org_id = ? AND baseline_id = ? AND asset_id = ? AND version_number = ?
                """, orgId, baselineId, assetId, version);
    }

    String lockPublishedBaseline(String orgId) {
        return jdbc.queryForObject("SELECT current_baseline_id FROM eam_org_scope WHERE org_id = ? FOR UPDATE",
                String.class, orgId);
    }

    boolean hasPublishedDependencies(String orgId, String baselineId, String assetId) {
        return exists("""
                SELECT COUNT(*) FROM eam_relation_version r
                JOIN eam_baseline_member m ON m.org_id = r.org_id AND m.asset_id = r.source_id
                    AND m.version_number = r.source_version
                WHERE r.org_id = ? AND m.baseline_id = ? AND r.target_id = ? AND r.source_id <> r.target_id
                """, orgId, baselineId, assetId);
    }

    List<String> publishedDependents(String orgId, String baselineId, String assetId) {
        return jdbc.query("""
                SELECT DISTINCT a.asset_type, a.code, v.asset_name, r.relation_type
                FROM eam_relation_version r
                JOIN eam_baseline_member m ON m.org_id = r.org_id AND m.asset_id = r.source_id
                    AND m.version_number = r.source_version
                JOIN eam_asset a ON a.org_id = r.org_id AND a.id = r.source_id
                JOIN eam_asset_version v ON v.org_id = r.org_id AND v.asset_id = r.source_id
                    AND v.version_number = r.source_version
                WHERE r.org_id = ? AND m.baseline_id = ? AND r.target_id = ? AND r.source_id <> r.target_id
                ORDER BY a.asset_type, a.code
                """, (rs, row) -> rs.getString("asset_type") + " · " + rs.getString("asset_name")
                + "（" + rs.getString("code") + "）通过 " + rs.getString("relation_type") + " 引用",
                orgId, baselineId, assetId);
    }

    Job findJob(Stored schedule, String trigger, String key, String comment) {
        return jdbc.query("""
                SELECT * FROM eam_report_job WHERE org_id = ? AND schedule_id = ? AND trigger_type = ? AND dispatch_key = ?
                """, (rs, row) -> {
            if (!Objects.equals(rs.getString("request_comment"), comment)) {
                throw conflict("Dispatch key was already used with a different comment");
            }
            return job(rs);
        }, schedule.orgId(), schedule.item().id(), trigger, key).stream().findFirst().orElse(null);
    }

    Job enqueue(Stored schedule, String trigger, String key, String comment, Instant scheduledFor, Instant now) {
        Item item = schedule.item();
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO eam_report_job (id, org_id, schedule_id, schedule_revision, trigger_type,
                    dispatch_key, request_comment, status, schedule_json, scheduled_for, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'QUEUED', ?, ?, ?)
                """, id, schedule.orgId(), item.id(), item.revision(), trigger, key, comment,
                item.data().toString(), timestamp(scheduledFor), timestamp(now));
        return new Job(id, item.id(), item.revision(), trigger, key, "QUEUED", item.data(), scheduledFor, now);
    }

    void advanceSchedule(Stored schedule, Instant nextRun) {
        jdbc.update("""
                UPDATE eam_operation SET next_run_at = ? WHERE org_id = ? AND collection = 'report-schedules' AND id = ?
                """, timestamp(nextRun), schedule.orgId(), schedule.item().id());
    }

    List<Job> jobs(String orgId, String id, int limit, int offset) {
        return jdbc.query("""
                SELECT * FROM eam_report_job WHERE org_id = ? AND schedule_id = ?
                ORDER BY created_at DESC, id LIMIT ? OFFSET ?
                """, (rs, row) -> job(rs), orgId, id, limit, offset);
    }

    List<Stored> dueSchedules(Instant now) {
        return jdbc.query("""
                SELECT * FROM eam_operation WHERE collection = 'report-schedules' AND status = 'ENABLED' AND next_run_at <= ?
                ORDER BY next_run_at, id LIMIT 50
                """, (rs, row) -> operation(rs), timestamp(now));
    }

    private Item item(ResultSet rs) throws SQLException {
        return new Item(rs.getString("id"), rs.getString("code"), rs.getString("name"), rs.getString("status"),
                rs.getString("description"), (ObjectNode) parse(rs.getString("data_json")), rs.getLong("revision"),
                instant(rs, "updated_at"));
    }

    private Stored operation(ResultSet rs) throws SQLException {
        return new Stored(item(rs), rs.getString("org_id"), rs.getString("project_id"), rs.getString("risk_id"),
                instant(rs, "next_run_at"));
    }

    private Job job(ResultSet rs) throws SQLException {
        return new Job(rs.getString("id"), rs.getString("schedule_id"), rs.getLong("schedule_revision"),
                rs.getString("trigger_type"), rs.getString("dispatch_key"), rs.getString("status"),
                parse(rs.getString("schedule_json")), instant(rs, "scheduled_for"), instant(rs, "created_at"));
    }

    private boolean exists(String query, Object... args) {
        return jdbc.queryForObject(query, Long.class, args) > 0;
    }

    static String string(JsonNode data, String key) {
        return data.path(key).textValue();
    }

    private static String riskSeverity(String collection, Item item) {
        return RISKS.equals(collection) ? string(item.data(), "severity") : null;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime timestamp(Instant time) {
        return time == null ? null : time.atOffset(ZoneOffset.UTC);
    }

    private JsonNode parse(String value) {
        if (value == null) {
            return null;
        }
        try {
            return json.readTree(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Invalid persisted catalog JSON", ex);
        }
    }
}
