package com.eam.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:eam-import-test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "eam.demo.enabled=true",
        "eam.demo.password=local-test-password",
        "eam.bootstrap.username=admin",
        "eam.bootstrap.password=local-test-password",
        "eam.bootstrap.org-id=import-test-org",
        "eam.import-dir=./target/import-test-data"
})
@AutoConfigureMockMvc
class ImportFlowTest {
    private static final String API = "/api/v1";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test
    void compactGraphSkipsNestedDiagramsAndKeepsReferencesAndEditableProperties() {
        var data = new CoreData(null, json);
        var raw = """
                {"level":"L3","flow":{"nodes":[{}],"edges":[{}]},"domainName":"信贷","inputEntities":["E"],"notes":"备注"}
                """;
        var process = data.attributes(raw, "PROCESS", "process");
        assertThat(process.path("level").asText()).isEqualTo("L3");
        assertThat(process.path("hasDiagram").asBoolean()).isTrue();
        assertThat(process.has("flow")).isFalse();
        assertThat(process.path("inputEntities").get(0).asText()).isEqualTo("E");
        assertThat(data.attributes(raw, "PROCESS", "domain").path("domainName").asText()).isEqualTo("信贷");
        assertThat(data.attributes(raw, "PROCESS", "maturity").path("hasDiagram").asBoolean()).isTrue();
        assertThat(data.attributes(raw, "ENTITY", "entity")).isEqualTo(data.node(raw));
        assertThat(data.attributes(raw, "PROCESS", "")).isEqualTo(data.node(raw));
    }

    @Test
    void objectViewKeepsEntityOwnershipAndLinkedActivitiesWithoutLoadingTheirDetails() {
        var data = new CoreData(null, json);
        var raw = "{\"subject\":\"信贷\",\"objectOwner\":\"业务部\"}";
        var object = new CoreData.Asset("o", "BO", "合同", "BUSINESS", "BUSINESS_OBJECT", "ACTIVE", 2, "org",
                data.attributes(raw, "BUSINESS_OBJECT", "object"), null);
        var entity = new CoreData.Asset("e", "BE", "贷款合同", "BUSINESS", "ENTITY", "ACTIVE", 1, "org",
                data.attributes("{\"businessObject\":\"合同\",\"primaryKey\":\"id\"}", "ENTITY", "object"), null);
        var activity = new CoreData.Asset("p", "BP", "签约", "BUSINESS", "PROCESS", "ACTIVE", 1, "org",
                data.attributes("{\"flow\":{}}", "PROCESS", "object"), null);
        var maps = new CoreData.Edge("m", "p", "o", "MAPS_TO");
        var belongs = new CoreData.Edge("b", "e", "o", "BELONGS_TO_OBJECT");
        var nodes = java.util.List.of(object, entity, activity);
        var result = data.businessGraph(new CoreData.Graph(nodes, java.util.List.of(maps)), "object", true);
        assertThat(result.nodes()).extracting(CoreData.Asset::id).containsExactly("o", "e", "p");
        assertThat(result.nodes().get(0).attributes()).isEqualTo(data.node(raw));
        assertThat(result.nodes().get(1).attributes()).isEqualTo(data.node("{\"businessObject\":\"合同\"}"));
        assertThat(result.nodes().get(2).attributes().isEmpty()).isTrue();
        var graph = new CoreData.Graph(nodes, java.util.List.of(maps, belongs));
        for (var view : java.util.List.of("object", "entity"))
            assertThat(data.businessGraph(graph, view, true).edges()).containsExactly(maps, belongs);
    }

    @Test
    void businessViewKeepsLinkedAndAttributeReferencedProcessesWithoutTheirDiagrams() {
        var data = new CoreData(null, json);
        var domain = new CoreData.Asset("d", "D", "信贷", "BUSINESS", "DOMAIN", "ACTIVE", 1, "o", json.createObjectNode(), null);
        var linked = new CoreData.Asset("p", "P", "审核", "BUSINESS", "PROCESS", "ACTIVE", 1, "o",
                json.valueToTree(Map.of("flow", "diagram")), null);
        var referenced = new CoreData.Asset("q", "Q", "复核", "BUSINESS", "PROCESS", "ACTIVE", 1, "o",
                json.valueToTree(Map.of("domainName", "信贷", "flow", "diagram")), null);
        var edge = new CoreData.Edge("r", "p", "d", "PART_OF");
        var graph = new CoreData.Graph(java.util.List.of(domain, linked, referenced), java.util.List.of(edge));
        var result = data.businessGraph(graph, "domain", true);
        assertThat(result.nodes()).extracting(CoreData.Asset::id).containsExactly("d", "p", "q");
        assertThat(result.edges()).containsExactly(edge);
        assertThat(result.nodes().get(2).attributes().path("domainName").asText()).isEqualTo("信贷");
        assertThat(result.nodes()).noneMatch(a -> a.attributes().has("flow"));
        assertThat(data.businessGraph(graph, "process", false)).isEqualTo(graph);
        var market = new CoreData.Asset("m", "M", "个人客户", "BUSINESS", "MARKET", "ACTIVE", 1, "o",
                json.valueToTree(Map.of("marketClass", "客户")), null);
        var product = new CoreData.Asset("a", "A", "贷款", "BUSINESS", "PRODUCT", "ACTIVE", 1, "o",
                json.valueToTree(Map.of("customers", "M", "notes", "备注")), null);
        var catalog = data.businessGraph(new CoreData.Graph(java.util.List.of(domain, market, product), java.util.List.of()), "market", true);
        assertThat(catalog.nodes()).extracting(CoreData.Asset::id).containsExactly("m", "a");
        assertThat(catalog.nodes().get(1).attributes().has("notes")).isFalse();
    }

    @Test
    void processTreeResolvesTaskWithinItsPublishedSheetAndTopic() throws Exception {
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(
                "jdbc:h2:mem:task_tree;MODE=PostgreSQL;DB_CLOSE_DELAY=-1"));
        jdbc.execute("CREATE TABLE eam_import_batch(id varchar,org_id varchar,state varchar)");
        jdbc.execute("CREATE TABLE eam_source_row(sheet_id varchar,org_id varchar,batch_id varchar,disposition varchar,cells_json varchar)");
        jdbc.execute("CREATE TABLE eam_batch_item(sheet_id varchar,org_id varchar,batch_id varchar,asset_type varchar,level varchar,asset_id varchar)");
        jdbc.execute("INSERT INTO eam_import_batch VALUES('b','o','PUBLISHED')");
        jdbc.execute("INSERT INTO eam_batch_item VALUES('s','o','b','PROCESS','L4','task')");
        jdbc.update("INSERT INTO eam_source_row VALUES('s','o','b','L3_REFERENCE',?)",
                json.writeValueAsString(Map.of("序号", "1-2-3", "流程名称", "复核")));
        var task = new CoreData.Asset("task","t","确认","BUSINESS","PROCESS","ACTIVE",1,"o",
                json.valueToTree(Map.of("topic","甲","level","L4","orderNo","1-2-3-4")),null);
        var first = new CoreData.Asset("a","a","复核","BUSINESS","PROCESS","ACTIVE",1,"o",
                json.valueToTree(Map.of("topic","甲","level","L3")),null);
        var other = new CoreData.Asset("b","b","复核","BUSINESS","PROCESS","ACTIVE",1,"o",
                json.valueToTree(Map.of("topic","乙","level","L3")),null);
        var data = new CoreData(jdbc, json);
        var graph = new CoreData.Graph(java.util.List.of(task,first,other), java.util.List.of());
        assertThat(data.withTaskParents("o",graph).edges()).containsExactly(new CoreData.Edge("tree:task","task","a","TREE_PARENT"));
        assertThat(graph.edges()).isEmpty();
        var linked = new CoreData.Graph(graph.nodes(),java.util.List.of(new CoreData.Edge("r","task","b","PART_OF")));
        assertThat(data.withTaskParents("o",linked)).isSameAs(linked);
    }

    private String login(String username) throws Exception {
        var body = mvc.perform(post(API + "/session/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("username", username, "password", "local-test-password"))))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(body).path("token").asText();
    }

    private JsonNode node(ResultActions action) throws Exception {
        return json.readTree(action.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private byte[] workbook(String sheetName, String[][] rows) throws Exception {
        try (var wb = new XSSFWorkbook(); var out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet(sheetName);
            for (int r = 0; r < rows.length; r++) {
                Row row = sheet.createRow(r);
                for (int c = 0; c < rows[r].length; c++) row.createCell(c).setCellValue(rows[r][c] == null ? "" : rows[r][c]);
            }
            wb.write(out);
            return out.toByteArray();
        }
    }

    private byte[] sampleZip() throws Exception {
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            add(zip, "03-实体模型/2.12业务对象清单_V0.1.xlsx", workbook("业务对象清单", new String[][] {
                    {"业务对象清单"}, {"名称", "目的", "定义", "范围", "主题", "业务对象负责人", "专项架构师-业务架构方向", "操作"},
                    {"客户", "统一客户视图", "客户主数据对象", "不包含交易", "资源项", "客户部", "架构师", "增加"},
                    {"合同", "合同管理", "合同主数据对象", "不包含执行", "协议", "合同部", "架构师", "修改"}
            }));
            add(zip, "03-实体模型/2.13实体清单_V0.1.xlsx", workbook("实体清单", new String[][] {
                    {"实体清单"}, {"*业务对象名称", "实体名称", "*是否核心实体", "目的", "定义", "范围", "*操作类型", "*操作"},
                    {"客户", "客户", "是", "识别客户", "客户实体", "不含账户", "IT落地", "新增"},
                    {"客户", "客户账户", "否", "管理账户", "账户实体", "不含客户", "IT落地", "新增"},
                    {"合同", "合同", "是", "管理合同", "合同实体", "不含附件", "手工操作", "删除"}
            }));
            add(zip, "03-实体模型/2.15实体关系定义清单_V0.1.xlsx", twoSheets());
            add(zip, "04-产品模型/2.17产品分类清单_V0.1.xlsx", workbook("产品分类清单", new String[][] {
                    {"产品线", "产品组", "基础产品", "对应客户现状表三级产品", "目的", "定义", "范围（包括/不包括）", "备注"},
                    {"存款", "对公存款", "活期存款", "对公活期;人民币活期", "吸收对公资金", "活期人民币存款", "包括对公；不包括个人", "备注"}
            }));
            add(zip, "02-流程模型/01-外汇交易/2.7价值流清单_外汇交易_V0.1.xlsx", workbook("价值流", new String[][] {
                    {"价值流清单"}, {"序号", "业务领域", "价值流编码", "价值流序号", "价值流", "价值流分类", "价值流目的", "价值流定义", "价值流范围-描述", "价值流范围-起点", "价值流范围-结束", "对应活动名单"},
                    {"1", "外汇交易", "VS-D01-01", "1", "制定外汇交易管理制度", "管理", "规范制度", "制定制度", "从触发到结束", "触发", "发布", "制定外汇交易管理办法与实施细则"}
            }));
        }
        return out.toByteArray();
    }

    private byte[] twoSheets() throws Exception {
        try (var wb = new XSSFWorkbook(); var out = new ByteArrayOutputStream()) {
            Sheet def = wb.createSheet("实体关系定义清单");
            String[][] ds = {{"关系ID", "关系名称", "关系类型", "关系描述", "约束条件", "业务规则"}, {"R001", "客户账户关联", "关联关系", "客户拥有账户", "一对多", "必须归属客户"}};
            for (int r = 0; r < ds.length; r++) {
                Row row = def.createRow(r);
                for (int c = 0; c < ds[r].length; c++) row.createCell(c).setCellValue(ds[r][c]);
            }
            Sheet edge = wb.createSheet("实体关系清单");
            String[][] es = {{"实体关系清单"}, {"from业务对象/业务实体", "to业务对象/业务实体", "关系ID"}, {"客户（业务对象：客户）", "客户账户（业务对象：客户）", "R001"}};
            for (int r = 0; r < es.length; r++) {
                Row row = edge.createRow(r);
                for (int c = 0; c < es[r].length; c++) row.createCell(c).setCellValue(es[r][c]);
            }
            wb.write(out);
            return out.toByteArray();
        }
    }

    private void add(ZipOutputStream zip, String name, byte[] bytes) throws Exception {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(bytes);
        zip.closeEntry();
    }

    private ResultActions upload(String token, byte[] zip) throws Exception {
        return mvc.perform(multipart(API + "/imports").file(new MockMultipartFile("files", "sample.zip", "application/zip", zip))
                .param("sourceSet", "test").param("packageVersion", "V0.1").param("reason", "自动化测试")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    @Test
    void importPipelineDecisionReviewPublishIdempotenceAndPurge() throws Exception {
        String designer = login("designer"), reviewer = login("reviewer"), admin = login("admin");
        JsonNode batch = node(upload(designer, sampleZip()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated()));
        String batchId = batch.path("id").asText();
        assertThat(batch.path("state").asText()).isEqualTo("NEEDS_ACTION");
        assertThat(batch.path("errorCount").asInt()).isEqualTo(1);
        JsonNode items = node(mvc.perform(get(API + "/imports/" + batchId + "/items").header(HttpHeaders.AUTHORIZATION, "Bearer " + designer)));
        assertThat(items.size()).isGreaterThanOrEqualTo(10);
        assertThat(items.findValuesAsText("name")).contains("客户", "合同", "客户账户", "活期存款", "制定外汇交易管理制度");
        assertThat(items.findValuesAsText("type")).contains("BUSINESS_OBJECT", "ENTITY", "PRODUCT", "LEGACY_PRODUCT", "PROCESS");

        JsonNode parsedLinks = node(mvc.perform(get(API + "/imports/" + batchId + "/links").header(HttpHeaders.AUTHORIZATION, "Bearer " + designer)));
        assertThat(parsedLinks.findValuesAsText("sourceRelationId")).contains("R001");
        JsonNode issues = node(mvc.perform(get(API + "/imports/" + batchId + "/issues").header(HttpHeaders.AUTHORIZATION, "Bearer " + designer)));
        JsonNode error = issues.findParents("severity").stream().filter(n -> "ERROR".equals(n.path("severity").asText())).findFirst().orElseThrow();
        JsonNode decided = node(mvc.perform(post(API + "/imports/" + batchId + "/decisions").contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + designer)
                .content(json.writeValueAsString(Map.of("issueIds", java.util.List.of(error.path("id").asText()), "action", "KEEP_ITEM", "reason", "测试确认"))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()));
        assertThat(decided.path("state").asText()).isEqualTo("READY");
        assertThat(decided.path("errorCount").asInt()).isZero();

        JsonNode submitted = node(mvc.perform(post(API + "/imports/" + batchId + "/actions").contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + designer).content(json.writeValueAsString(Map.of("action", "SUBMIT", "comment", "送审"))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()));
        assertThat(submitted.path("state").asText()).isEqualTo("IN_REVIEW");
        JsonNode published = node(mvc.perform(post(API + "/imports/" + batchId + "/reviews").contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewer).content(json.writeValueAsString(Map.of("decision", "APPROVE", "comment", "通过"))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()));
        assertThat(published.path("state").asText()).isEqualTo("PUBLISHED");
        assertThat(published.path("publishedBaselineId").asText()).isNotBlank();

        JsonNode graph = node(mvc.perform(get(API + "/modeling/graph").header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)));
        assertThat(graph.path("nodes").findValuesAsText("name")).contains("客户", "合同", "活期存款");
        assertThat(graph.path("nodes").findValuesAsText("type")).doesNotContain("PRODUCT_CATEGORY");
        JsonNode tree = node(mvc.perform(get(API + "/modeling/graph").param("productTree", "true").param("businessView", "product")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)));
        assertThat(tree.path("nodes").findValuesAsText("name")).doesNotContain("制定外汇交易管理制度");
        JsonNode processes = node(mvc.perform(get(API + "/modeling/graph").param("businessView", "process")
                .param("baselineId", published.path("publishedBaselineId").asText())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)));
        assertThat(processes.path("nodes").findValuesAsText("name")).contains("制定外汇交易管理制度");
        JsonNode compact = node(mvc.perform(get(API + "/modeling/graph").param("businessView", "compare").param("compact", "true")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)));
        assertThat(compact.path("baselineId")).isEqualTo(published.path("publishedBaselineId"));
        assertThat(compact.path("nodes").findValuesAsText("name")).contains("制定外汇交易管理制度");
        for (var row : compact.path("nodes")) {
            assertThat(row.path("type").asText()).isEqualTo("PROCESS");
            assertThat(row.path("attributes").isEmpty()).isTrue();
        }
        mvc.perform(get(API + "/modeling/graph").param("businessView", "compare").param("compact", "true")
                .param("knownBaselineId", compact.path("baselineId").asText()).header(HttpHeaders.AUTHORIZATION, "Bearer " + admin))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNoContent());
        JsonNode details = node(mvc.perform(get(API + "/modeling/graph").param("businessView", "processDetails").param("compact", "true")
                .param("baselineId", compact.path("baselineId").asText()).header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)));
        var expected = json.createArrayNode();
        for (var asset : processes.path("nodes")) if ("PROCESS".equals(asset.path("type").asText())) expected.add(asset);
        assertThat(details.path("nodes")).isEqualTo(expected);
        JsonNode summary = node(mvc.perform(get(API + "/workbench/overview").header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)));
        assertThat(summary.path("assetCount").asInt()).isEqualTo(graph.path("nodes").size());
        var products = new java.util.HashMap<String, String>();
        for (var asset : tree.path("nodes")) {
            String tier = asset.path("attributes").path("productTier").asText();
            if (!tier.isBlank()) products.put(tier + asset.path("name").asText(), asset.path("id").asText());
        }
        var parents = new java.util.HashMap<String, String>();
        for (var edge : tree.path("edges")) {
            if ("TREE_PARENT".equals(edge.path("type").asText())) parents.put(edge.path("sourceId").asText(), edge.path("targetId").asText());
        }
        assertThat(products).containsKeys("产品线存款", "产品组对公存款", "基础产品活期存款");
        assertThat(parents).containsEntry(products.get("基础产品活期存款"), products.get("产品组对公存款"))
                .containsEntry(products.get("产品组对公存款"), products.get("产品线存款"));
        JsonNode relations = node(mvc.perform(get(API + "/modeling/relations").header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)));
        assertThat(relations.findValuesAsText("sourceRelationId")).contains("R001");
        assertThat(relations.findValuesAsText("name")).contains("客户账户关联");

        JsonNode second = node(upload(designer, sampleZip()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated()));
        assertThat(second.path("state").asText()).isEqualTo("READY");
        assertThat(second.path("errorCount").asInt()).isZero();
        String secondId = second.path("id").asText();
        JsonNode resubmitted = node(mvc.perform(post(API + "/imports/" + secondId + "/actions").contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + designer).content(json.writeValueAsString(Map.of("action", "SUBMIT", "comment", "重复导入"))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()));
        assertThat(resubmitted.path("state").asText()).isEqualTo("NO_CHANGE");

        JsonNode purged = node(mvc.perform(post(API + "/admin/demo-data/purge").contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .content(json.writeValueAsString(Map.of("confirm", "PURGE-DEMO-DATA", "purgeNonAdminUsers", true))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()));
        assertThat(purged.path("purged").asBoolean()).isTrue();
        admin = login("admin");
        JsonNode empty = node(mvc.perform(get(API + "/modeling/assets").header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)));
        assertThat(empty.size()).isZero();
    }
}
