package com.eam.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:relation-foundation;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "eam.demo.enabled=true",
        "eam.demo.password=local-test-password",
        "eam.bootstrap.username=admin",
        "eam.bootstrap.password=local-test-password",
        "eam.bootstrap.org-id=relation-test"
})
@AutoConfigureMockMvc
class RelationFoundationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;

    JsonNode request(String token, String method, String path, Object body, int expected) throws Exception {
        var builder = switch (method) {
            case "GET" -> get("/api/v1" + path);
            case "POST" -> post("/api/v1" + path);
            default -> throw new IllegalArgumentException(method);
        };
        if (body != null) builder.contentType("application/json").content(json.writeValueAsBytes(body));
        if (token != null) builder.header("Authorization", token);
        var response = mvc.perform(builder).andReturn().getResponse();
        assertEquals(expected, response.getStatus(), response.getContentAsString());
        return response.getContentAsByteArray().length == 0 ? json.nullNode()
                : json.readTree(response.getContentAsByteArray());
    }

    String login(String username) throws Exception {
        return "Bearer " + request(null, "POST", "/session/login",
                Map.of("username", username, "password", "local-test-password"), 200).path("token").asText();
    }

    JsonNode submitAndApprove(String author, String reviewer, String draftId, int revision) throws Exception {
        var change = request(author, "POST", "/governance/changes", Map.of("draftId", draftId,
                "draftRevision", revision, "reason", "关系底座集成测试"), 201);
        return request(reviewer, "POST", "/governance/changes/" + change.path("id").asText() + "/decisions",
                Map.of("decision", "APPROVE"), 200);
    }

    String createReleasedAsset(String author, String reviewer, String code, String name) throws Exception {
        var draft = request(author, "POST", "/modeling/drafts", Map.of(
                "code", code, "name", name, "domain", "APPLICATION", "type", "SYSTEM",
                "attributes", Map.of()), 201);
        var released = submitAndApprove(author, reviewer, draft.path("id").asText(), draft.path("revision").asInt());
        return released.path("assetId").asText();
    }

    JsonNode findDraft(String token, String draftId) throws Exception {
        for (JsonNode draft : request(token, "GET", "/modeling/drafts", null, 200)) {
            if (draft.path("id").asText().equals(draftId)) return draft;
        }
        throw new AssertionError("draft not found: " + draftId);
    }

    @Test
    void relationCatalogAndGraphEdgesAreAvailable() throws Exception {
        String token = login("designer");
        List<String> codes = new ArrayList<>();
        for (JsonNode row : request(token, "GET", "/modeling/relation-types", null, 200)) codes.add(row.path("code").asText());
        assertTrue(codes.containsAll(List.of("SUPPORTS", "PART_OF", "CONTAINS", "IN_TOPIC", "USES_COMPONENT")));
        var support = request(token, "GET", "/modeling/relation-types", null, 200);
        assertTrue(java.util.stream.StreamSupport.stream(support.spliterator(), false)
                .anyMatch(row -> row.path("code").asText().equals("SUPPORTS")
                        && row.path("impactMode").asText().equals("BOTH")
                        && row.path("category").asText().equals("DEPENDENCY")));
        assertTrue(java.util.stream.StreamSupport.stream(support.spliterator(), false)
                .anyMatch(row -> row.path("code").asText().equals("IN_TOPIC")
                        && row.path("impactMode").asText().equals("NONE")));
    }

    @Test
    void relationLifecycleFromEitherSideAndValidation() throws Exception {
        String author = login("designer");
        String reviewer = login("reviewer");
        String viewer = login("viewer");
        var a = createReleasedAsset(author, reviewer, "RF-A", "关系底座源资产");
        var b = createReleasedAsset(author, reviewer, "RF-B", "关系底座目标资产");
        String sourceId = a;
        String targetId = b;

        // 关系类型候选必须检查源/目标资产类型。
        request(author, "POST", "/modeling/relations/changes", Map.of(
                "operation", "ADD", "sourceId", sourceId, "targetId", targetId,
                "type", "USES_COMPONENT"), 422);

        var firstDraft = request(author, "POST", "/modeling/assets/" + sourceId + "/working-draft", Map.of(), 200);
        assertEquals(true, firstDraft.path("created").asBoolean());
        var secondDraft = request(author, "POST", "/modeling/assets/" + sourceId + "/working-draft", Map.of(), 200);
        assertEquals(false, secondDraft.path("created").asBoolean());
        assertEquals(firstDraft.path("draft").path("id").asText(), secondDraft.path("draft").path("id").asText());

        var candidate = request(author, "GET", "/modeling/relation-candidates?sourceId=" + sourceId
                + "&type=SUPPORTS&keyword=RF-B", null, 200);
        assertEquals(targetId, candidate.get(0).path("id").asText());
        request(viewer, "POST", "/modeling/relations/changes", Map.of(
                "operation", "ADD", "sourceId", sourceId, "targetId", targetId, "type", "SUPPORTS"), 403);

        var added = request(author, "POST", "/modeling/relations/changes", Map.of(
                "operation", "ADD", "sourceId", sourceId, "targetId", targetId, "type", "SUPPORTS",
                "relationKey", "business_supports", "name", "业务支撑",
                "metadataJson", "{\"description\":\"源资产支撑目标资产\",\"businessRule\":\"目标受影响\"}"), 200);
        assertEquals(false, added.path("created").asBoolean());
        String draftId = added.path("draftId").asText();
        var draft = findDraft(author, draftId);
        assertTrue(draft.path("relations").toString().contains("\"targetId\":\"" + targetId + "\""));
        assertTrue(draft.path("relations").toString().contains("business_supports"));

        request(author, "POST", "/modeling/relations/changes", Map.of(
                "operation", "ADD", "sourceId", sourceId, "targetId", targetId, "type", "SUPPORTS",
                "relationKey", "business_supports"), 409);
        submitAndApprove(author, reviewer, draftId, added.path("revision").asInt());

        var incoming = request(author, "GET", "/modeling/relations/query?assetId=" + targetId + "&direction=IN", null, 200);
        assertEquals(1, incoming.path("total").asInt());
        assertEquals("IN", incoming.path("items").get(0).path("direction").asText());
        assertEquals("SUPPORTS", incoming.path("items").get(0).path("type").asText());
        assertEquals("业务支撑", incoming.path("items").get(0).path("name").asText());
        assertEquals("源资产支撑目标资产", incoming.path("items").get(0).path("metadata").path("description").asText());

        var removed = request(author, "POST", "/modeling/relations/changes", Map.of(
                "operation", "REMOVE", "sourceId", sourceId,
                "previousTargetId", targetId, "previousType", "SUPPORTS",
                "previousRelationKey", "business_supports"), 200);
        assertEquals(true, removed.path("created").asBoolean());
        var afterRemove = findDraft(author, removed.path("draftId").asText());
        assertTrue(!afterRemove.path("relations").toString().contains("business_supports"));
    }

    @Test
    void inverseRelationAndSimulationPolicy() throws Exception {
        String author = login("designer");
        String reviewer = login("reviewer");
        var a = createReleasedAsset(author, reviewer, "RF-PART", "上级资产");
        var b = createReleasedAsset(author, reviewer, "RF-CHILD", "下级资产");
        String child = b;
        String parent = a;
        var parentOf = request(author, "POST", "/modeling/relations/changes", Map.of(
                "operation", "ADD", "sourceId", child, "targetId", parent, "type", "PART_OF"), 200);
        submitAndApprove(author, reviewer, parentOf.path("draftId").asText(), parentOf.path("revision").asInt());
        request(author, "POST", "/modeling/relations/changes", Map.of(
                "operation", "ADD", "sourceId", parent, "targetId", child, "type", "CONTAINS"), 422);

        var nodes = List.of(
                new CoreData.Asset("rf-a", "A", "A", "APPLICATION", "SYSTEM", "ACTIVE", 1, "relation-test", json.createObjectNode(), OffsetDateTime.now()),
                new CoreData.Asset("rf-b", "B", "B", "APPLICATION", "SYSTEM", "ACTIVE", 1, "relation-test", json.createObjectNode(), OffsetDateTime.now()),
                new CoreData.Asset("rf-c", "C", "C", "APPLICATION", "SYSTEM", "ACTIVE", 1, "relation-test", json.createObjectNode(), OffsetDateTime.now()));
        var graph = new CoreData.Graph(nodes, List.of(
                new CoreData.Edge("rf-topic", "rf-a", "rf-b", "IN_TOPIC"),
                new CoreData.Edge("rf-support", "rf-a", "rf-c", "SUPPORTS")));
        Map<String, String> modes = new HashMap<>();
        modes.put("IN_TOPIC", "NONE");
        modes.put("SUPPORTS", "FORWARD");
        var impacted = Simulation.traverse(graph, List.of("rf-a"), 2, modes);
        assertEquals(1, impacted.totalCount());
        assertEquals("rf-c", impacted.impactedAssets().get(0).assetId());
        var reverseImpacted = Simulation.traverse(graph, List.of("rf-c"), 2, modes);
        assertEquals(0, reverseImpacted.totalCount());
    }
}
