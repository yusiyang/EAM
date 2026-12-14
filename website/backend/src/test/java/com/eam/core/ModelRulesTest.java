package com.eam.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.eam.core.CoreData.Asset;
import com.eam.core.CoreData.Edge;
import com.eam.core.CoreData.Graph;
import com.eam.core.CoreData.Relation;
import com.eam.core.Modeling.DraftRow;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.server.ResponseStatusException;

class ModelRulesTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Graph EMPTY = new Graph(List.of(), List.of());
    private static final String ER = """
            {"er":{"nodes":[
              {"id":"a","name":"客户","x":1,"y":2,"fields":[{"id":"pk","name":"编号","type":"int","pk":true}]},
              {"id":"b","name":"合同","x":3,"y":4,"fields":[{"id":"pk","name":"编号","type":"int","pk":true},
              {"id":"fk","name":"客户号","type":"INT","pk":false}]}],
              "edges":[{"id":"r","source":"a","target":"b","sourceField":"pk","targetField":"fk","cardinality":"1:N"}]}}
            """;
    private static final String FLOW = """
            {"flow":{"nodes":[{"id":"s","name":"开始","type":"start"},{"id":"t","name":"处理","type":"task"},
              {"id":"g","name":"复核","type":"gateway"},{"id":"e","name":"结束","type":"end"}],
              "edges":[{"id":"1","from":"s","to":"t"},{"id":"2","from":"t","to":"g"},
              {"id":"3","from":"g","to":"t"},{"id":"4","from":"g","to":"e"}]}}
            """;

    private DraftRow draft(String attrs, Relation... links) throws Exception {
        JsonNode attributes = JSON.readTree(attrs);
        return new DraftRow("draft", "a", "user", null, null, 1, "DATA", attributes.has("flow") ? "PROCESS" : "ENTITY",
                "A", "Asset", attributes, List.of(links), "DRAFT", null);
    }

    @Test
    void productBreakdownAndMarketCategoriesFollowModelDefinitions() throws Exception {
        var line = new Asset("line", "PL", "结算产品线", "BUSINESS", "PRODUCT", "ACTIVE", 1, "org",
                JSON.readTree("{\"productTier\":\"产品线\"}"), null);
        var graph = new Graph(List.of(line), List.of());
        var attributes = JSON.createObjectNode().put("parentCode", "PL").put("productTier", "基础产品");
        var group = new DraftRow("draft", "group", "user", null, null, 1, "BUSINESS", "PRODUCT", "PG", "支付",
                attributes, List.of(), "DRAFT", null);
        var ex = assertThrows(ResponseStatusException.class, () -> ModelRules.validate(group, graph, null));
        assertThat(ex.getBody().getProperties()).containsEntry("rule", "BUSINESS_LEVEL");
        attributes.put("productTier", "产品组");
        assertThat(ModelRules.validate(group, graph, null).checks()).contains("BUSINESS_CLASSIFICATION");
        var market = new DraftRow("draft", "market", "user", null, null, 1, "BUSINESS", "MARKET", "CH", "网银",
                JSON.createObjectNode().put("marketClass", "产品组"), List.of(), "DRAFT", null);
        assertThrows(ResponseStatusException.class, () -> ModelRules.validate(market, graph, null));
    }

    private void invalid(String attrs, String rule) {
        var ex = assertThrows(ResponseStatusException.class, () -> ModelRules.validate(draft(attrs), EMPTY, null));
        assertThat(ex.getStatusCode().value()).isEqualTo(422);
        assertThat(ex.getBody().getProperties()).containsEntry("rule", rule);
    }

    @Test
    void checksMixedHierarchyAndExcludesNonHierarchicalLinks() throws Exception {
        var b = new Asset("b", "B", "B", "DATA", "ENTITY", "ACTIVE", 1, "org", JSON.readTree("{}"), null);
        var c = new Asset("c", "C", "C", "DATA", "ENTITY", "ACTIVE", 1, "org", JSON.readTree("{\"parentCode\":\"a\"}"), null);
        var graph = new Graph(List.of(b, c), List.of(new Edge("bc", "b", "c", "PART_OF")));
        var ex = assertThrows(ResponseStatusException.class, () -> ModelRules.validate(draft("{}", new Relation("b", "PART_OF")), graph, null));
        assertThat(ex.getBody().getProperties()).containsEntry("rule", "HIERARCHY_CYCLE");
        assertThat(ModelRules.validate(draft("{}", new Relation("b", "READS")), graph, null).status()).isEqualTo("PASSED");
        invalid("{\"parentCode\":\" a \"}", "HIERARCHY_CYCLE");
        invalid("{\"parentCode\":\"unknown\"}", "PARENT_REFERENCE");
    }

    @Test
    void flowLoopsNeedAnEntryAndAnExit() throws Exception {
        assertThat(ModelRules.validate(draft(FLOW), EMPTY, null).checks()).contains("FLOW_REACHABILITY");
        invalid(FLOW.replace("\"s\",\"to\":\"t\"", "\"s\",\"to\":\"e\""), "FLOW_REACHABILITY");
        invalid(FLOW.replace("\"g\",\"to\":\"e\"", "\"s\",\"to\":\"e\""), "FLOW_REACHABILITY");
        invalid(FLOW.replace("\"start\"", "\"task\""), "FLOW_BOUNDARY");
        invalid(FLOW.replace("\"end\"", "\"task\""), "FLOW_BOUNDARY");
        invalid(FLOW.replace("\"to\":\"e\"", "\"to\":\"x\""), "FLOW_EDGE");
        invalid(FLOW.replace("\"id\":\"4\"", "\"id\":\"3\""), "GRAPH_UNIQUE");
    }

    @Test
    void erChecksFieldOwnershipKeysTypesAndUniqueness() throws Exception {
        assertThat(ModelRules.validate(draft(ER), EMPTY, null).checks()).contains("ER_FOREIGN_KEY");
        ModelRules.validate(draft(ER.replace("1:N", "1:1")), EMPTY, null);
        ModelRules.validate(draft(ER.replace("1:N", "N:M").replace("\"targetField\":\"fk\"", "\"targetField\":\"pk\"")), EMPTY, null);
        invalid("{\"er\":null}", "ER_STRUCTURE");
        invalid(ER.replace("1:N", "N:1"), "ER_CARDINALITY");
        invalid(ER.replace("1:N", "N:M"), "ER_FOREIGN_KEY");
        invalid(ER.replace("INT", "DATE"), "ER_FOREIGN_KEY");
        invalid(ER.replace("true", "false"), "ER_PRIMARY_KEY");
        invalid(ER.replace("\"sourceField\":\"pk\"", "\"sourceField\":\"fk\""), "ER_REFERENCE");
        invalid(ER.replace("\"targetField\":\"fk\"", "\"targetField\":\"客户号\""), "ER_REFERENCE");
        invalid(ER.replace("\"source\":\"a\"", "\"source\":\"b\""), "ER_REFERENCE");
        invalid(ER.replace("客户号", "编号"), "GRAPH_UNIQUE");
        invalid(ER.replace("合同", "客户"), "GRAPH_UNIQUE");
        invalid(ER.replace("\"fk\"", "\"pk\""), "GRAPH_UNIQUE");
    }

    @ParameterizedTest
    @ValueSource(strings = {"PAUSED", "TERMINATED", "CLOSED"})
    void blocksInactiveProjects(String status) {
        var ex = assertThrows(ResponseStatusException.class, () -> ModelRules.validate(draft("{}"), EMPTY, status));
        assertThat(ex.getBody().getProperties()).containsEntry("rule", "PROJECT_REFERENCE");
    }
}
