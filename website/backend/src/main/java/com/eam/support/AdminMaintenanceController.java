package com.eam.support;

import com.eam.security.Access;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/admin/demo-data")
class AdminMaintenanceController {
    private static final String CONFIRM = "PURGE-DEMO-DATA";
    private static final List<String> TABLES = List.of(
            "eam_import_job", "eam_batch_review", "eam_batch_submission", "eam_model_release",
            "eam_quality_issue", "eam_batch_link", "eam_batch_item", "eam_source_binding", "eam_source_slide",
            "eam_source_supplement", "eam_source_row", "eam_source_sheet", "eam_source_file", "eam_import_batch",
            "eam_source_identity",
            "eam_outbox", "eam_release_job", "eam_report_job", "eam_catalog_audit", "eam_operation",
            "eam_simulation_run", "eam_review", "eam_change_round", "eam_change", "eam_draft",
            "eam_baseline_member", "eam_baseline", "eam_relation_version", "eam_asset_version", "eam_asset",
            "eam_attachment", "eam_audit", "eam_session", "eam_project");
    private final JdbcTemplate jdbc;

    AdminMaintenanceController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    record PurgeRequest(String confirm, Boolean purgeNonAdminUsers) {}

    @PostMapping("/purge")
    @Transactional
    Map<String, Object> purge(@RequestHeader(name = "X-Confirm-Purge", required = false) String header,
                              @RequestBody(required = false) PurgeRequest request) {
        Access.require("ADMIN");
        var actor = Access.user();
        String confirmation = request == null ? header : request.confirm();
        if (!CONFIRM.equals(confirmation)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Purge confirmation is required");
        }
        var counts = new LinkedHashMap<String, Object>();
        jdbc.update("UPDATE eam_org_scope SET current_baseline_id = NULL WHERE org_id = ?", actor.orgId());
        for (String table : TABLES) {
            int deleted = table.equals("eam_session")
                    ? jdbc.update("DELETE FROM eam_session WHERE user_id IN (SELECT id FROM eam_user WHERE org_id = ?)", actor.orgId())
                    : jdbc.update("DELETE FROM " + table + " WHERE org_id = ?", actor.orgId());
            counts.put(table, deleted);
        }
        boolean purgeUsers = request == null || request.purgeNonAdminUsers() == null || request.purgeNonAdminUsers();
        if (purgeUsers) {
            counts.put("eam_user", jdbc.update("DELETE FROM eam_user WHERE org_id = ? AND id <> ?", actor.orgId(), actor.id()));
        }
        jdbc.update("""
                INSERT INTO eam_audit (id, org_id, actor_id, action, entity_type, entity_id, occurred_at, details_json)
                VALUES (?, ?, ?, 'DEMO_DATA_PURGED', 'ORG', ?, ?, ?)
                """, java.util.UUID.randomUUID().toString(), actor.orgId(), actor.id(), actor.orgId(),
                java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC), "{\"scope\":\"organization\"}");
        return Map.of("purged", true, "orgId", actor.orgId(), "counts", counts);
    }
}
