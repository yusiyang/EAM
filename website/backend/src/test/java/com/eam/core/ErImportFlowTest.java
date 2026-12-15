package com.eam.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:eam-er-test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "eam.demo.enabled=true",
        "eam.demo.password=local-test-password",
        "eam.bootstrap.username=admin",
        "eam.bootstrap.password=local-test-password",
        "eam.bootstrap.org-id=er-test-org",
        "eam.import-dir=./target/er-test-data"
})
@AutoConfigureMockMvc
class ErImportFlowTest {
    private static final String API = "/api/v1";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    private String login(String username) throws Exception {
        String body = mvc.perform(post(API + "/session/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", username, "password", "local-test-password"))))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(body).path("token").asText();
    }

    private JsonNode node(ResultActions action) throws Exception {
        return json.readTree(action.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private String drawio(String entityTitle, String secondEntity, String fieldName) {
        return """
                <mxfile host="app.diagrams.net"><diagram id="p1" name="测试专题实体模型"><mxGraphModel><root>
                <mxCell id="0"/><mxCell id="1" parent="0"/>
                <mxCell id="e_%1$s" value="" style="rounded=1;fillColor=#fff2cc;" vertex="1" parent="1"><mxGeometry x="40" y="40" width="300" height="170" as="geometry"/></mxCell>
                <mxCell id="e_%1$s_h" value="%1$s" style="" vertex="1" parent="1"><mxGeometry x="40" y="40" width="120" height="20" as="geometry"/></mxCell>
                <mxCell id="e_%1$s_b" value="&lt;div&gt;PK 客户编号&lt;/div&gt;&lt;div&gt;客户名称&lt;/div&gt;" style="" vertex="1" parent="1"><mxGeometry x="40" y="60" width="300" height="120" as="geometry"/></mxCell>
                <mxCell id="e_%2$s" value="" style="rounded=1;fillColor=#dbeef3;" vertex="1" parent="1"><mxGeometry x="420" y="40" width="300" height="170" as="geometry"/></mxCell>
                <mxCell id="e_%2$s_h" value="%2$s" style="" vertex="1" parent="1"><mxGeometry x="420" y="40" width="120" height="20" as="geometry"/></mxCell>
                <mxCell id="e_%2$s_b" value="&lt;div&gt;PK 合同编号&lt;/div&gt;&lt;div&gt;FK 客户编号&lt;/div&gt;&lt;div&gt;%3$s&lt;/div&gt;" style="" vertex="1" parent="1"><mxGeometry x="420" y="60" width="300" height="120" as="geometry"/></mxCell>
                <mxCell id="edge1" value="1:N" style="edgeStyle=orthogonalEdgeStyle;endArrow=ERmany;" edge="1" parent="1" source="e_%1$s" target="e_%2$s"><mxGeometry relative="1" as="geometry"/></mxCell>
                </root></mxGraphModel></diagram></mxfile>
                """.formatted(entityTitle, secondEntity, fieldName);
    }

    private byte[] zip(String name, String content) throws Exception {
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            zip.putNextEntry(new ZipEntry("实体ER图-drawio/中油财务公司-" + name + "-实体模型.drawio"));
            zip.write(content.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return out.toByteArray();
    }

    private ResultActions upload(String token, byte[] zip) throws Exception {
        return mvc.perform(multipart(API + "/er/imports").file(new MockMultipartFile("files", "实体ER图-drawio.zip", "application/zip", zip))
                .param("sourceSet", "实体ER图").param("packageVersion", "V1").param("reason", "自动化测试")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private JsonNode waitFinished(String token, String batchId) throws Exception {
        JsonNode current = null;
        for (int i = 0; i < 100; i++) {
            current = node(mvc.perform(get(API + "/er/imports/" + batchId).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)));
            String state = current.path("state").asText();
            if (!List.of("PROCESSING", "PARSING").contains(state)) return current;
            Thread.sleep(100);
        }
        return current;
    }

    @Test
    void incrementalPublishPreservesFormalAssetAndIsIdempotent() throws Exception {
        String designer = login("designer"), reviewer = login("reviewer"), viewer = login("viewer");
        String baseline = "base-existing-1";
        String existingId = "11111111-1111-4111-8111-111111111111";
        OffsetDateTime now = OffsetDateTime.now();
        jdbc.update("INSERT INTO eam_baseline (id, org_id, sequence_number, previous_id, created_at) VALUES (?, 'er-test-org', 1, NULL, ?)", baseline, now);
        jdbc.update("INSERT INTO eam_asset (id, org_id, domain, asset_type, code, current_version) VALUES (?, 'er-test-org', 'BUSINESS', 'ENTITY', 'EXIST-CUSTOMER', 1)", existingId);
        jdbc.update("INSERT INTO eam_asset_version (org_id, asset_id, version_number, asset_name, status, attributes_json, created_at) VALUES ('er-test-org', ?, 1, '客户', 'ACTIVE', ?, ?)", existingId, "{\"description\":\"已有正式定义\"}", now);
        jdbc.update("INSERT INTO eam_baseline_member (org_id, baseline_id, asset_id, version_number) VALUES ('er-test-org', ?, ?, 1)", baseline, existingId);
        jdbc.update("UPDATE eam_org_scope SET current_baseline_id = ? WHERE org_id = 'er-test-org'", baseline);

        byte[] package1 = zip("测试专题", drawio("客户", "合同", "签订日期"));
        JsonNode created = node(upload(designer, package1).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isAccepted()));
        String batchId = created.path("id").asText();
        JsonNode finished = waitFinished(designer, batchId);
        assertThat(finished.path("state").asText()).as(finished.toString()).isEqualTo("NEEDS_DECISION");
        assertThat(finished.path("fileCount").asInt()).isEqualTo(1);
        assertThat(finished.path("cardCount").asInt()).isEqualTo(2);
        assertThat(finished.path("fieldCount").asInt()).isEqualTo(5);
        JsonNode issues = node(mvc.perform(get(API + "/er/imports/" + batchId + "/issues").header(HttpHeaders.AUTHORIZATION, "Bearer " + designer)));
        assertThat(issues.findValuesAsText("ruleCode")).contains("ER07");
        // Unmatched entity must be blocked until confirmed as create.
        mvc.perform(post(API + "/er/imports/" + batchId + "/actions").header(HttpHeaders.AUTHORIZATION, "Bearer " + designer)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("action", "SUBMIT"))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnprocessableEntity());
        JsonNode decided = node(mvc.perform(post(API + "/er/imports/" + batchId + "/decisions").header(HttpHeaders.AUTHORIZATION, "Bearer " + designer)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("ruleCode", "ER07", "action", "CREATE", "reason", "测试确认新建"))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()));
        assertThat(decided.path("state").asText()).as(decided.toString()).isEqualTo("READY");
        JsonNode submitted = node(mvc.perform(post(API + "/er/imports/" + batchId + "/actions").header(HttpHeaders.AUTHORIZATION, "Bearer " + designer)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("action", "SUBMIT"))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()));
        assertThat(submitted.path("state").asText()).isEqualTo("IN_REVIEW");
        JsonNode pendingApprovals = node(mvc.perform(get(API + "/workbench/approvals").header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewer)));
        assertThat(pendingApprovals.findValuesAsText("source")).contains("ER_IMPORT");
        JsonNode reviewerOverview = node(mvc.perform(get(API + "/workbench/overview").header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewer)));
        assertThat(reviewerOverview.path("pendingCount").asLong()).isGreaterThanOrEqualTo(1);
        // Self review endpoint is rejected for designer role before create check.
        mvc.perform(post(API + "/er/imports/" + batchId + "/reviews").header(HttpHeaders.AUTHORIZATION, "Bearer " + designer)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("decision", "APPROVE"))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
        JsonNode published = node(mvc.perform(post(API + "/er/imports/" + batchId + "/reviews").header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewer)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("decision", "APPROVE", "comment", "测试通过"))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()));
        assertThat(published.path("state").asText()).as(published.toString()).isEqualTo("PUBLISHED");
        JsonNode reviewList = node(mvc.perform(get(API + "/er/imports/" + batchId + "/reviews").header(HttpHeaders.AUTHORIZATION, "Bearer " + designer)));
        assertThat(reviewList.size()).isEqualTo(1);
        JsonNode pagedEntities = node(mvc.perform(get(API + "/modeling/assets?domain=BUSINESS&types=ENTITY&page=1&pageSize=1").header(HttpHeaders.AUTHORIZATION, "Bearer " + designer)));
        assertThat(pagedEntities.path("total").asInt()).isEqualTo(2);
        assertThat(pagedEntities.path("types").toString()).contains("ENTITY");
        assertThat(pagedEntities.path("items").size()).isEqualTo(1);
        String newBaseline = published.path("publishedBaselineId").asText();
        assertThat(newBaseline).isNotBlank().isNotEqualTo(baseline);

        // Original formal asset version and identity are untouched.
        Map<String, Object> oldAsset = jdbc.queryForMap("SELECT a.id, a.code, a.current_version, v.attributes_json FROM eam_asset a JOIN eam_asset_version v ON v.org_id = a.org_id AND v.asset_id = a.id AND v.version_number = 1 WHERE a.id = ?", existingId);
        assertThat(oldAsset.get("code")).isEqualTo("EXIST-CUSTOMER");
        assertThat(String.valueOf(oldAsset.get("attributes_json"))).contains("已有正式定义");
        assertThat(jdbc.queryForObject("SELECT version_number FROM eam_baseline_member WHERE org_id = 'er-test-org' AND baseline_id = ? AND asset_id = ?", Integer.class, baseline, existingId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM eam_er_baseline_member WHERE org_id = 'er-test-org' AND baseline_id = ?", Integer.class, newBaseline)).isGreaterThanOrEqualTo(5);

        // Queries read the selected baseline and expose field/relation details.
        JsonNode diagrams = node(mvc.perform(get(API + "/er/diagrams?baselineId=" + newBaseline).header(HttpHeaders.AUTHORIZATION, "Bearer " + viewer)));
        assertThat(diagrams.path("total").asInt()).isEqualTo(1);
        String diagramId = diagrams.path("items").get(0).path("id").asText();
        JsonNode diagram = node(mvc.perform(get(API + "/er/diagrams/" + diagramId + "?baselineId=" + newBaseline).header(HttpHeaders.AUTHORIZATION, "Bearer " + viewer)));
        assertThat(diagram.path("payload").path("pages").get(0).path("cards").size()).isEqualTo(2);
        JsonNode attributes = node(mvc.perform(get(API + "/er/attributes?entityId=" + existingId + "&baselineId=" + newBaseline).header(HttpHeaders.AUTHORIZATION, "Bearer " + viewer)));
        assertThat(attributes.path("total").asInt()).isEqualTo(2);
        JsonNode relations = node(mvc.perform(get(API + "/er/relations?entityId=" + existingId + "&baselineId=" + newBaseline).header(HttpHeaders.AUTHORIZATION, "Bearer " + viewer)));
        assertThat(relations.path("total").asInt()).isEqualTo(1);
        // Old baseline does not see ER objects added by the newer baseline.
        JsonNode oldDiagrams = node(mvc.perform(get(API + "/er/diagrams?baselineId=" + baseline).header(HttpHeaders.AUTHORIZATION, "Bearer " + viewer)));
        assertThat(oldDiagrams.path("total").asInt()).isZero();

        // Same package again: no duplicate asset/version and no new baseline.
        JsonNode again = node(upload(designer, package1).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isAccepted()));
        String againId = again.path("id").asText();
        JsonNode againDone = waitFinished(designer, againId);
        assertThat(againDone.path("state").asText()).as(againDone.toString()).isEqualTo("READY");
        assertThat(againDone.path("issueCount").asInt()).isZero();
        mvc.perform(post(API + "/er/imports/" + againId + "/actions").header(HttpHeaders.AUTHORIZATION, "Bearer " + designer)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("action", "SUBMIT"))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        JsonNode noChange = node(mvc.perform(post(API + "/er/imports/" + againId + "/reviews").header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewer)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("decision", "APPROVE"))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()));
        assertThat(noChange.path("state").asText()).as(noChange.toString()).isEqualTo("NO_CHANGE");
        assertThat(noChange.path("publishedBaselineId").asText()).isEqualTo(newBaseline);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM eam_asset WHERE org_id = 'er-test-org' AND domain = 'BUSINESS' AND asset_type = 'ENTITY'", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM eam_baseline WHERE org_id = 'er-test-org'", Integer.class)).isEqualTo(2);
    }
}
