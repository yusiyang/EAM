package com.eam.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(properties = {
        "spring.datasource.url=${catalog.test.jdbc-url:jdbc:h2:mem:catalog-http;MODE=PostgreSQL;DB_CLOSE_DELAY=-1}",
        "spring.datasource.username=${catalog.test.jdbc-user:sa}", "spring.datasource.password=",
        "eam.demo.enabled=false", "eam.bootstrap.enabled=false", "eam.catalog.report-scheduler.enabled=false"
})
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CatalogHttpTest {
    private static final String PROJECTS = "/api/v1/projects";
    private static final String OPERATIONS = "/api/v1/operations/";
    private static final String PASSWORD = "catalog-test-password";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired CatalogService catalog;

    private final String org = id();
    private final String otherOrg = id();
    private String designer;
    private String reviewer;
    private String viewer;
    private String outsider;

    @BeforeAll
    void loginUsers() throws Exception {
        jdbc.update("INSERT INTO eam_org_scope (org_id) VALUES (?)", org);
        jdbc.update("INSERT INTO eam_org_scope (org_id) VALUES (?)", otherOrg);
        String hash = encoder.encode(PASSWORD);
        designer = user(org, "catalog-designer", "DESIGNER", hash);
        reviewer = user(org, "catalog-reviewer", "REVIEWER", hash);
        viewer = user(org, "catalog-viewer", "VIEWER", hash);
        outsider = user(otherOrg, "catalog-outsider", "ADMIN", hash);
    }

    @Test
    void allowlistsCollectionsAndDataAndEnforcesScopedRevisionsAndReviewRoles() throws Exception {
        mvc.perform(get(OPERATIONS + "catalog")).andExpect(status().isUnauthorized());
        var definitions = read(get(OPERATIONS + "catalog"), viewer, 200);
        assertThat(definitions).hasSize(25);
        assertThat(definitions.findValuesAsText("collection")).contains("report-schedules", "retirements");
        read(get(OPERATIONS + "unregistered"), designer, 404);
        read(get(OPERATIONS + "admin-config"), designer, 403);

        String path = OPERATIONS + "business-templates";
        var data = Map.of("templateType", "PROCESS", "version", "1", "modelRef", "flow-v1");
        send(post(path), viewer, doc("TPL", data), 403);
        send(post(path), designer, doc("TPL", Map.of("templateType", "unregistered")), 400);
        var validation = json.valueToTree(doc("TPL", data));
        ((com.fasterxml.jackson.databind.node.ObjectNode) validation.get("data")).putNull("orgId");
        send(post(path), designer, validation, 400);
        var created = send(post(path), designer, doc("TPL", data), 201);
        String item = path + "/" + recordId(created);
        send(post(path), designer, doc("TPL", data), 409);
        send(post(path), outsider, doc("TPL", data), 201);
        var outsiders = read(get(path), outsider, 200);
        assertThat(outsiders).hasSize(1);
        assertThat(recordId(outsiders.get(0))).isNotEqualTo(recordId(created));
        read(get(item), outsider, 404);
        read(get(item + "/audit"), outsider, 404);
        send(patch(item), outsider, Map.of("revision", 1, "name", "Unscoped"), 404);
        send(patch(item), designer, Map.of("revision", 1, "code", "CHANGED"), 400);
        var edited = send(patch(item), designer, Map.of("revision", 1, "code", "TPL", "name", "Updated"), 200);
        assertThat(edited.path("revision").asLong()).isEqualTo(2);
        send(patch(item), designer, Map.of("revision", 1, "name", "Stale"), 409);
        act(item, designer, "submit", null, 200);
        act(item, designer, "approve", null, 403);
        act(item, reviewer, "publish", null, 409);
        act(item, reviewer, "approve", null, 200);
        var published = act(item, reviewer, "publish", null, 200);
        assertThat(published.path("status").asText()).isEqualTo("PUBLISHED");
        var audit = read(get(item + "/audit"), viewer, 200);
        assertThat(audit.findValuesAsText("action")).containsExactly("publish", "approve", "submit", "patch", "create");
        assertThat(audit.get(0).path("before").path("status").asText()).isEqualTo("APPROVED");
    }

    @Test
    void projectRequiresApprovedEvidenceAndRechecksRisksAndPublishedBaseline() throws Exception {
        var project = send(post(PROJECTS), designer,
                Map.of("code", "PROJECT", "name", "Project", "sourceSystem", "pmo", "sourceId", "ext-project"), 201);
        send(post(PROJECTS), designer,
                Map.of("code", "PROJECT-DUP", "name", "Duplicate", "sourceSystem", "pmo", "sourceId", "ext-project"), 409);
        String projectId = recordId(project);
        String path = PROJECTS + "/" + projectId;
        read(get(path), outsider, 404);
        act(path, designer, "start_implementation", null, 409);
        String gatePath = OPERATIONS + "project-gates";
        var pre = send(post(gatePath), designer, doc("PRE", Map.of("projectId", projectId,
                "gateType", "PRE_REVIEW", "planVersionId", "plan-v1", "attachmentVersionIds", List.of("design-v1"),
                "expiresAt", Instant.now().plusSeconds(600).toString())), 201);
        String gate = gatePath + "/" + recordId(pre);
        act(path, designer, "submit-pre-review", recordId(pre), 200);
        act(path, reviewer, "approve_pre_review", Map.of("gateId", recordId(pre)), 409);
        act(gate, designer, "submit", null, 200);
        act(gate, reviewer, "approve", "review-001", 200);
        act(path, reviewer, "approve_pre_review", recordId(pre), 200);
        act(path, designer, "pause", null, 200);
        assertThat(act(path, designer, "resume", null, 200).path("status").asText()).isEqualTo("PRE_REVIEW_APPROVED");
        act(path, designer, "start_implementation", null, 200);

        String baselineId = baseline(null, 1);
        var broken = send(post(gatePath), designer, doc("GO-MISSING", Map.of("projectId", projectId,
                "gateType", "GO_LIVE", "baselineIds", List.of(baselineId),
                "expiresAt", Instant.now().plusSeconds(600).toString())), 201);
        act(gatePath + "/" + recordId(broken), designer, "submit", null, 400);
        var expired = send(post(gatePath), designer, doc("GO-EXPIRED", Map.of("projectId", projectId,
                "gateType", "GO_LIVE", "baselineIds", List.of(baselineId), "deploymentScope", "Production",
                "architectureDiagramId", "diagram", "designDocumentId", "design", "operationsManualId", "manual",
                "expiresAt", Instant.now().minusSeconds(600).toString())), 201);
        act(gatePath + "/" + recordId(expired), designer, "submit", null, 409);
        var go = goLiveGate(gatePath, "GO", projectId, baselineId);
        act(path, designer, "submit_go_live", recordId(go), 200);
        act(path, reviewer, "approve_go_live", recordId(go), 200);
        var risk = send(post(OPERATIONS + "risks"), designer, doc("PROJECT-RISK", Map.of("projectId", projectId,
                "riskType", "COMPLIANCE", "severity", "HIGH", "owner", "Architecture")), 201);
        act(path, reviewer, "go_live", null, 409);
        act(OPERATIONS + "risks/" + recordId(risk), reviewer, "close", "verified", 200);

        String assetId = asset();
        String newBaseline = baseline(assetId, 2);
        act(path, reviewer, "go_live", null, 409);
        act(path, designer, "reopen_go_live", null, 200);
        var refreshed = goLiveGate(gatePath, "GO-REFRESH", projectId, newBaseline);
        act(path, designer, "submit_go_live", recordId(refreshed), 200);
        act(path, reviewer, "approve_go_live", recordId(refreshed), 200);
        act(path, reviewer, "go_live", null, 200);

        String closeouts = OPERATIONS + "project-closeouts";
        var closeoutData = Map.of("projectId", projectId, "topologyId", "topology", "interfaceDocumentId", "interface",
                "implementationPlanId", "plan", "assetVersionIds", List.of(assetId + ":1"), "baselineIds", List.of(newBaseline));
        var closeout = send(post(closeouts), designer, doc("CLOSE", closeoutData), 201);
        act(path, designer, "submit_closeout", recordId(closeout), 200);
        act(path, reviewer, "closeout", recordId(closeout), 409);
        act(closeouts + "/" + recordId(closeout), designer, "submit", null, 200);
        act(closeouts + "/" + recordId(closeout), reviewer, "approve", "acceptance-1", 200);
        assertThat(act(path, reviewer, "closeout", recordId(closeout), 200).path("status").asText()).isEqualTo("CLOSED");
        assertThat(read(get(path + "/audit"), viewer, 200).findValuesAsText("action")).contains("pause", "go_live", "closeout");
    }

    @Test
    void aRiskCanCloseOnlyAfterItsRemediationsAreVerified() throws Exception {
        String overview = "/api/v1/workbench/overview";
        long before = read(get(overview), viewer, 200).path("riskCount").asLong();
        var risk = send(post(OPERATIONS + "risks"), designer,
                doc("RISK", Map.of("severity", "MEDIUM", "riskType", "OBSOLESCENCE", "owner", "Architecture")), 201);
        assertThat(read(get(overview), viewer, 200).path("riskCount").asLong()).isEqualTo(before + 1);
        String riskPath = OPERATIONS + "risks/" + recordId(risk);
        var data = doc("REMEDIATION", Map.of("riskId", recordId(risk), "owner", "Platform",
                "correctiveAction", "Replace component", "dueDate", "2030-06-30"));
        send(post(OPERATIONS + "remediations"), outsider, data, 404);
        var remediation = send(post(OPERATIONS + "remediations"), designer, data, 201);
        String remediationPath = OPERATIONS + "remediations/" + recordId(remediation);
        act(riskPath, reviewer, "close", "verified", 409);
        act(remediationPath, designer, "start", null, 200);
        act(remediationPath, designer, "submit_verification", null, 400);
        act(remediationPath, designer, "submit_verification", "proof-1", 200);
        act(remediationPath, reviewer, "close", "verification-1", 200);
        act(riskPath, reviewer, "close", "risk-verification", 200);
        act(remediationPath, reviewer, "reopen", null, 409);
        act(riskPath, reviewer, "reopen", null, 200);
        act(remediationPath, reviewer, "reopen", null, 200);
    }

    @Test
    void reportDispatchPersistsOneJobPerKeyAndQueuesScheduledOccurrencesOnce() throws Exception {
        String path = OPERATIONS + "report-schedules";
        var data = Map.of("reportType", "RISK_REGISTER", "cron", "0 */5 * * * *", "timeZone", "UTC", "format", "CSV");
        var schedule = send(post(path), designer, doc("SCHEDULE", data), 201);
        String scheduleId = recordId(schedule);
        String item = path + "/" + scheduleId;
        act(item, designer, "enable", null, 200);
        act(item, designer, "dispatch", null, 400);
        var threads = Executors.newFixedThreadPool(2);
        try {
            var tasks = threads.invokeAll(List.of(
                    () -> read(post(item + "/actions").header("Idempotency-Key", "dispatch-1").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"action\":\"dispatch\",\"comment\":\"Run report\"}"), designer, 200),
                    () -> act(item, designer, "dispatch", "dispatch-1", 200, "Run report")));
            for (var task : tasks) {
                task.get();
            }
        } finally {
            threads.shutdownNow();
        }
        act(item, designer, "dispatch", "dispatch-1", 409, "Changed comment");
        var manual = read(get(item + "/jobs"), viewer, 200);
        assertThat(manual).hasSize(1);
        assertThat(manual.get(0).path("status").asText()).isEqualTo("QUEUED");
        Instant due = jdbc.queryForObject("SELECT next_run_at FROM eam_operation WHERE id = ?", OffsetDateTime.class, scheduleId).toInstant();
        catalog.enqueueDue(org, scheduleId, due);
        catalog.enqueueDue(org, scheduleId, due);
        assertThat(read(get(item + "/jobs"), viewer, 200).findValuesAsText("triggerType"))
                .containsExactlyInAnyOrder("MANUAL", "SCHEDULED");
        assertThat(read(get(item + "/audit"), designer, 200).findValuesAsText("action"))
                .containsExactly("dispatch_scheduled", "dispatch", "enable", "create");
        read(get(item + "/jobs"), outsider, 404);
        act(item, designer, "pause", null, 200);
        act(item, designer, "dispatch", "dispatch-1", 200, "Run report");
        assertThat(read(get(item + "/jobs"), viewer, 200)).hasSize(2);
    }

    private JsonNode goLiveGate(String path, String code, String projectId, String baselineId) throws Exception {
        var gate = send(post(path), designer, doc(code, Map.of("projectId", projectId, "gateType", "GO_LIVE",
                "baselineIds", List.of(baselineId), "deploymentScope", "Production", "architectureDiagramId", "diagram",
                "designDocumentId", "design", "operationsManualId", "manual", "expiresAt", Instant.now().plusSeconds(600).toString())), 201);
        act(path + "/" + recordId(gate), designer, "submit", null, 200);
        act(path + "/" + recordId(gate), reviewer, "approve", "go-live-approval", 200);
        return gate;
    }

    private String asset() {
        String id = id();
        jdbc.update("INSERT INTO eam_asset (id, org_id, domain, asset_type, code, current_version) VALUES (?, ?, ?, ?, ?, 1)",
                id, org, "APPLICATION", "SYSTEM", "CATALOG-ASSET");
        jdbc.update("""
                INSERT INTO eam_asset_version (org_id, asset_id, version_number, asset_name, status, attributes_json, created_at)
                VALUES (?, ?, 1, 'Published application', 'ACTIVE', '{}', ?)
                """, org, id, OffsetDateTime.now(ZoneOffset.UTC));
        return id;
    }

    private String baseline(String assetId, int sequence) {
        String id = id();
        jdbc.update("INSERT INTO eam_baseline (id, org_id, sequence_number, created_at) VALUES (?, ?, ?, ?)",
                id, org, sequence, OffsetDateTime.now(ZoneOffset.UTC));
        if (assetId != null) {
            jdbc.update("INSERT INTO eam_baseline_member (org_id, baseline_id, asset_id, version_number) VALUES (?, ?, ?, 1)", org, id, assetId);
        }
        jdbc.update("UPDATE eam_org_scope SET current_baseline_id = ? WHERE org_id = ?", id, org);
        return id;
    }

    private String user(String orgId, String username, String role, String hash) throws Exception {
        jdbc.update("""
                INSERT INTO eam_user (id, org_id, username, display_name, role, password_hash, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, id(), orgId, username, username, role, hash, OffsetDateTime.now(ZoneOffset.UTC));
        return send(post("/api/v1/session/login"), null, Map.of("username", username, "password", PASSWORD), 200).path("token").asText();
    }

    private JsonNode act(String path, String token, String action, Object evidence, int httpStatus) throws Exception {
        return act(path, token, action, evidence, httpStatus, "Catalog test action");
    }

    private JsonNode act(String path, String token, String action, Object evidence, int httpStatus, String comment) throws Exception {
        Object body = evidence == null ? Map.of("action", action, "comment", comment)
                : Map.of("action", action, "comment", comment, "evidence", evidence);
        return send(post(path + "/actions"), token, body, httpStatus);
    }

    private JsonNode send(MockHttpServletRequestBuilder request, String token, Object body, int httpStatus) throws Exception {
        return read(request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)), token, httpStatus);
    }

    private JsonNode read(MockHttpServletRequestBuilder request, String token, int httpStatus) throws Exception {
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        var response = mvc.perform(request).andExpect(status().is(httpStatus)).andReturn().getResponse();
        String content = response.getContentAsString();
        return content.isEmpty() ? json.missingNode() : json.readTree(content);
    }

    private static Map<String, Object> doc(String code, Map<String, ?> data) {
        return Map.of("code", code, "name", code, "description", "Catalog test record", "data", data);
    }

    private static String recordId(JsonNode node) {
        return node.path("id").asText();
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }
}
