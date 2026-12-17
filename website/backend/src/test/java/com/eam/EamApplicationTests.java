package com.eam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:eam-core-test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "eam.demo.enabled=true",
        "eam.demo.password=local-test-password",
        "eam.bootstrap.username=admin",
        "eam.bootstrap.password=local-test-password",
        "eam.bootstrap.org-id=core-test-org"
})
@AutoConfigureMockMvc
class EamApplicationTests {
    private static final String API = "/api/v1";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    @Test
    void sessionAuthorizationAndRevocation() throws Exception {
        mvc.perform(get(API + "/session/me")).andExpect(status().isUnauthorized());
        mvc.perform(get(API + "/modeling/graph")).andExpect(status().isUnauthorized());
        mvc.perform(get(API + "/actuator/health")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(post(API + "/session/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"designer\",\"password\":\"wrong-password\"}"))
                .andExpect(status().isUnauthorized());
        var token = login("viewer");
        mvc.perform(get(API + "/session/me").header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.role").value("VIEWER"));
        mvc.perform(get(API + "/admin/users").header(HttpHeaders.AUTHORIZATION, token)).andExpect(status().isForbidden());
        request(token, "/modeling/drafts", Map.of("name", "Viewers cannot draft")).andExpect(status().isForbidden());
        mvc.perform(post(API + "/session/logout").header(HttpHeaders.AUTHORIZATION, token)).andExpect(status().isNoContent());
        mvc.perform(get(API + "/session/me").header(HttpHeaders.AUTHORIZATION, token)).andExpect(status().isUnauthorized());
    }

    @Test
    void publishCompareAndResubmitStaleRoundWithoutChangingOldBaseline() throws Exception {
        String designer = login("designer"), reviewer = login("reviewer"), admin = login("admin");
        String otherOrg = "core-test-other";
        jdbc.update("INSERT INTO eam_org_scope (org_id) VALUES (?)", otherOrg);
        String projectId = createProject("core-test-org");
        String otherProjectId = createProject(otherOrg);
        JsonNode firstDraft = newDraft(designer, "CORE-A", "=1+1");
        JsonNode secondDraft = newDraft(designer, "CORE-B", "Consumer");
        String firstChange = submit(designer, firstDraft).path("id").asText();
        request(designer, "/governance/changes", Map.of("draftId", secondDraft.path("id").asText(), "draftRevision", 1,
                "reason", "Project-bound change", "projectId", otherProjectId)).andExpect(status().isNotFound());
        String secondChange = response(request(designer, "/governance/changes", Map.of("draftId", secondDraft.path("id").asText(),
                "draftRevision", 1, "reason", "Project-bound change", "projectId", projectId)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.rounds[0].projectStatus").value("IMPLEMENTING"))).path("id").asText();
        request(admin, decisionPath(firstChange), Map.of("decision", "APPROVE")).andExpect(status().isForbidden());
        request(designer, decisionPath(firstChange), Map.of("decision", "APPROVE")).andExpect(status().isForbidden());

        var first = response(request(reviewer, decisionPath(firstChange), Map.of("decision", "APPROVE"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RELEASED")));
        String firstBaseline = first.path("baselineId").asText();
        String firstAsset = first.path("assetId").asText();
        request(reviewer, decisionPath(firstChange), Map.of("decision", "APPROVE"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.baselineId").value(firstBaseline));
        mvc.perform(get(API + "/reporting/exports").param("kind", "assets").header(HttpHeaders.AUTHORIZATION, reviewer))
                .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("\"'=1+1\"")));

        request(reviewer, decisionPath(secondChange), Map.of("decision", "APPROVE"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RESUBMISSION_REQUIRED"));
        String secondDraftId = secondDraft.path("id").asText();
        edit(designer, secondDraftId, Map.of("revision", 9, "name", "Stale edit"))
                .andExpect(status().isPreconditionFailed()).andExpect(jsonPath("$.currentRevision").value(1));
        edit(designer, secondDraftId, Map.of("revision", 1, "name", "Consumer revised", "relations",
                new Object[] { Map.of("targetId", firstAsset, "type", "DEPENDS_ON") }))
                .andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(2));
        request(designer, "/governance/changes/" + secondChange + "/retry", Map.of())
                .andExpect(status().isOk()).andExpect(jsonPath("$.round").value(2));
        request(reviewer, decisionPath(secondChange), Map.of("decision", "APPROVE", "round", 1))
                .andExpect(status().isConflict());
        var second = response(request(reviewer, decisionPath(secondChange), Map.of("decision", "APPROVE", "round", 2))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RELEASED"))
                .andExpect(jsonPath("$.rounds[0].snapshot.name").value("Consumer")));
        String secondAsset = second.path("assetId").asText();
        mvc.perform(get(API + "/governance/baselines/" + firstBaseline).header(HttpHeaders.AUTHORIZATION, reviewer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.assets.length()").value(1));
        mvc.perform(get(API + "/modeling/graph").header(HttpHeaders.AUTHORIZATION, reviewer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.nodes.length()").value(2))
                .andExpect(jsonPath("$.nodes[0].updatedAt").isNotEmpty())
                .andExpect(jsonPath("$.edges[0].targetId").value(firstAsset));
        request(reviewer, "/simulation/runs", Map.of("assetId", secondAsset, "maxDepth", 2, "scenario", "UPGRADE"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.result.impactedAssets[0].assetId").value(firstAsset));
        mvc.perform(get(API + "/workbench/overview").header(HttpHeaders.AUTHORIZATION, reviewer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.assetCount").value(2))
                .andExpect(jsonPath("$.baselineCount").value(2));

        var editDraft = response(request(designer, "/modeling/drafts", Map.of("assetId", firstAsset, "name", "Updated A"))
                .andExpect(status().isCreated()));
        var editChange = submit(designer, editDraft);
        assertThat(editChange.path("previousVersion").path("name").asText()).isEqualTo("=1+1");
        request(reviewer, decisionPath(editChange.path("id").asText()), Map.of("decision", "RETURN", "round", 1,
                "comment", "Clarify the name"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RETURNED"));
        edit(designer, editDraft.path("id").asText(), Map.of("revision", 1, "name", "Clarified A")).andExpect(status().isOk());
        String editChangeId = editChange.path("id").asText();
        var revised = Map.of("draftId", editDraft.path("id").asText(), "draftRevision", 2, "reason", "Clarified after review");
        String submissions = "/governance/changes/" + editChangeId + "/submissions";
        request(designer, submissions, revised).andExpect(status().isCreated())
                .andExpect(jsonPath("$.snapshot.name").value("Clarified A"))
                .andExpect(jsonPath("$.rounds[0].reason").value("Core workflow test"));
        request(designer, submissions, revised).andExpect(status().isCreated()).andExpect(jsonPath("$.round").value(2));

        // Force the outbox write to fail after asset, baseline, job and audit writes have been attempted.
        jdbc.execute("ALTER TABLE eam_outbox ADD CONSTRAINT test_publication_failure CHECK (event_type <> 'BaselinePublished' "
                + "OR aggregate_id <> '" + UUID.fromString(editChangeId) + "')");
        try {
            request(reviewer, decisionPath(editChangeId), Map.of("decision", "APPROVE", "round", 2))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RELEASE_FAILED"));
            mvc.perform(get(API + "/modeling/assets/" + firstAsset).header(HttpHeaders.AUTHORIZATION, reviewer))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM eam_baseline WHERE org_id = 'core-test-org'", Integer.class))
                    .isEqualTo(2);
        } finally {
            jdbc.execute("ALTER TABLE eam_outbox DROP CONSTRAINT test_publication_failure");
        }
        request(designer, "/governance/changes/" + editChangeId + "/retry", Map.of())
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RELEASED"));
        mvc.perform(get(API + "/modeling/assets/" + firstAsset).param("version", "1").header(HttpHeaders.AUTHORIZATION, reviewer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("=1+1"));

        jdbc.update("""
                INSERT INTO eam_user (id, org_id, username, display_name, role, password_hash, created_at)
                SELECT ?, ?, 'other-viewer', 'Other Viewer', 'VIEWER', password_hash, ? FROM eam_user WHERE username = 'viewer'
                """, UUID.randomUUID().toString(), otherOrg, OffsetDateTime.now());
        String other = login("other-viewer");
        mvc.perform(get(API + "/modeling/assets/" + firstAsset).header(HttpHeaders.AUTHORIZATION, other))
                .andExpect(status().isNotFound());
        mvc.perform(get(API + "/governance/baselines/" + firstBaseline).header(HttpHeaders.AUTHORIZATION, other))
                .andExpect(status().isNotFound());
        mvc.perform(get(API + "/workbench/overview").header(HttpHeaders.AUTHORIZATION, other))
                .andExpect(status().isOk()).andExpect(jsonPath("$.assetCount").value(0));
    }

    @Test
    void incompleteGraphCanBeSavedButCannotFreezeOrReplaceAnEarlierRound() throws Exception {
        String designer = login("designer"), reviewer = login("reviewer");
        var incomplete = json.readTree("{\"flow\":{\"nodes\":[],\"edges\":[]}}");
        var draft = response(request(designer, "/modeling/drafts", Map.of("domain", "BUSINESS", "type", "PROCESS",
                "code", "FLOW-TEST", "name", "审批流程", "attributes", incomplete)).andExpect(status().isCreated()));
        String id = draft.path("id").asText();
        request(designer, "/governance/changes", Map.of("draftId", id, "draftRevision", 1, "reason", "test"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.validation.status").value("FAILED"))
                .andExpect(jsonPath("$.rule").value("FLOW_STRUCTURE"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM eam_change WHERE draft_id = ?", Integer.class, id)).isZero();
        var complete = json.readTree("""
                {"flow":{"nodes":[{"id":"s","type":"start","name":"开始"},{"id":"e","type":"end","name":"结束"}],
                "edges":[{"id":"link","from":"s","to":"e"}]}}
                """);
        var saved = response(edit(designer, id, Map.of("revision", 1, "attributes", complete)).andExpect(status().isOk()));
        var change = submit(designer, saved);
        String changeId = change.path("id").asText();
        assertThat(change.at("/validation/evidence/FLOW_REACHABILITY/reachable").asInt()).isEqualTo(2);
        request(reviewer, decisionPath(changeId), Map.of("decision", "RETURN", "comment", "补充"))
                .andExpect(status().isOk());
        edit(designer, id, Map.of("revision", 2, "attributes", incomplete)).andExpect(status().isOk());
        String path = "/governance/changes/" + changeId;
        request(designer, path + "/retry", Map.of()).andExpect(status().isUnprocessableEntity());
        request(designer, path + "/submissions", Map.of("draftId", id, "draftRevision", 3, "reason", "test"))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(get(API + path).header(HttpHeaders.AUTHORIZATION, designer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RETURNED")).andExpect(jsonPath("$.rounds.length()").value(1))
                .andExpect(jsonPath("$.rounds[0].validation.evidence.FLOW_REACHABILITY.reachable").value(2));
        edit(designer, id, Map.of("revision", 3, "attributes", complete)).andExpect(status().isOk());
    }

    @Test
    void projectPausedDuringReviewRequiresResubmission() throws Exception {
        String designer = login("designer"), reviewer = login("reviewer");
        String project = createProject("core-test-org");
        var draft = newDraft(designer, "CHECK-PAUSE", "项目状态复核");
        var change = response(request(designer, "/governance/changes", Map.of("draftId", draft.path("id").asText(),
                "draftRevision", 1, "reason", "test", "projectId", project)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.validation.evidence.PROJECT_REFERENCE").value("IMPLEMENTING")));
        jdbc.update("UPDATE eam_project SET status = 'PAUSED' WHERE id = ?", project);
        String id = change.path("id").asText();
        request(reviewer, decisionPath(id), Map.of("decision", "APPROVE")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESUBMISSION_REQUIRED"));
        request(designer, "/governance/changes/" + id + "/retry", Map.of()).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.rule").value("PROJECT_REFERENCE"));
    }

    private String createProject(String orgId) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO eam_project (id, org_id, code, name, status, description, data_json, revision, updated_at)
                VALUES (?, ?, ?, 'Test project', 'IMPLEMENTING', '', '{}', 1, ?)
                """, id, orgId, "PROJECT-" + id, OffsetDateTime.now());
        return id;
    }

    @Test
    void personalLedgerIsScopedAndReadIsIdempotent() throws Exception {
        String designer=login("designer"), reviewer=login("reviewer"), other=login("other-viewer");
        String prefs=API+"/workbench/preferences/workspace";
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(prefs)
                .header(HttpHeaders.AUTHORIZATION, designer).contentType(MediaType.APPLICATION_JSON).content("{\"layout\":1}"))
                .andExpect(status().isOk());
        for (String token:List.of(reviewer,other)) mvc.perform(get(prefs).header(HttpHeaders.AUTHORIZATION,token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.layout").doesNotExist());
        mvc.perform(get(API+"/workbench/history?keyword=PREFERENCE_SAVED").header(HttpHeaders.AUTHORIZATION,designer))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].ip").isNotEmpty());
        var meeting=Map.of("title","review-test","at",OffsetDateTime.now().plusDays(1).toString());
        request(designer,"/workbench/meetings",meeting).andExpect(status().isForbidden());
        request(reviewer,"/workbench/meetings",meeting).andExpect(status().isOk());
        var inbox=response(mvc.perform(get(API+"/workbench/messages?category=MEETING&unread=true")
                .header(HttpHeaders.AUTHORIZATION,reviewer)).andExpect(status().isOk()));
        var keys=List.of(inbox.get(0).get("id").asText());
        int index=0;
        for (String token:List.of(other,designer,reviewer,reviewer)) {
            var result=response(request(token,"/workbench/messages/read",keys).andExpect(status().isOk()));
            assertThat(result.get("count").asInt()).isEqualTo(index++==2?1:0);
        }
    }

    private JsonNode newDraft(String token, String code, String name) throws Exception {
        return response(request(token, "/modeling/drafts", Map.of("domain", "APPLICATION", "type", "SYSTEM",
                "code", code, "name", name, "attributes", Map.of("tier", 1))).andExpect(status().isCreated()));
    }

    private JsonNode submit(String token, JsonNode draft) throws Exception {
        return response(request(token, "/governance/changes", Map.of("draftId", draft.path("id").asText(),
                "draftRevision", draft.path("revision").asInt(), "reason", "Core workflow test"))
                .andExpect(status().isCreated()));
    }

    private String login(String username) throws Exception {
        var credentials = json.writeValueAsString(Map.of("username", username, "password", "local-test-password"));
        var result = mvc.perform(post(API + "/session/login").contentType(MediaType.APPLICATION_JSON).content(credentials))
                .andExpect(status().isOk());
        return "Bearer " + response(result).path("token").asText();
    }

    private ResultActions request(String token, String path, Object payload) throws Exception {
        return mvc.perform(post(API + path).header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload)));
    }

    private ResultActions edit(String token, String id, Object payload) throws Exception {
        return mvc.perform(patch(API + "/modeling/drafts/" + id).header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload)));
    }

    private JsonNode response(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }

    private String decisionPath(String changeId) {
        return "/governance/changes/" + changeId + "/decisions";
    }
}
