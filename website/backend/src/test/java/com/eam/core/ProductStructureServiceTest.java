package com.eam.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.eam.security.Access.CurrentUser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:product-structure;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
class ProductStructureServiceTest {
    @Autowired ProductStructureService structures;
    @Autowired Modeling modeling;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    private CurrentUser createActor(String role) {
        String org = UUID.randomUUID().toString();
        String userId = UUID.randomUUID().toString();
        String suffix = userId.substring(0, 8);
        jdbc.update("INSERT INTO eam_org_scope(org_id) VALUES (?)", org);
        jdbc.update("""
                INSERT INTO eam_user(id, org_id, username, display_name, role, password_hash, active, created_at)
                VALUES (?, ?, ?, ?, ?, 'unused', true, ?)
                """, userId, org, "user-" + suffix, "Test " + role, role, OffsetDateTime.now());
        goLive(org);
        return new CurrentUser(userId, "user-" + suffix, "Test " + role, role, org);
    }

    private void goLive(String org) {
        String baseline = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO eam_baseline(id, org_id, sequence_number, previous_id, created_at) VALUES (?, ?, 1, NULL, ?)",
                baseline, org, OffsetDateTime.now());
        jdbc.update("UPDATE eam_org_scope SET current_baseline_id = ? WHERE org_id = ?", baseline, org);
    }

    private String insertAsset(String org, String type, String code, String name, int version, Object attributes) {
        String id = UUID.randomUUID().toString();
        Object effectiveAttributes = attributes == null ? Map.of() : attributes;
        jdbc.update("INSERT INTO eam_asset(id, org_id, domain, asset_type, code, current_version) VALUES (?, ?, 'BUSINESS', ?, ?, ?)",
                id, org, type, code, version);
        jdbc.update("""
                INSERT INTO eam_asset_version(org_id, asset_id, version_number, asset_name, status, attributes_json, created_at)
                VALUES (?, ?, ?, ?, 'ACTIVE', ?, ?)
                """, org, id, version, name, write(effectiveAttributes), OffsetDateTime.now());
        jdbc.update("INSERT INTO eam_baseline_member(org_id, baseline_id, asset_id, version_number) VALUES (?, (SELECT current_baseline_id FROM eam_org_scope WHERE org_id = ?), ?, ?)",
                org, org, id, version);
        return id;
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private void insertRelation(String org, String sourceId, int sourceVersion, String targetId, String type, String key, String metadata) {
        jdbc.update("""
                INSERT INTO eam_relation_version(id, org_id, source_id, source_version, target_id, relation_type,
                    relation_key, relation_name, metadata_json)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID().toString(), org, sourceId, sourceVersion, targetId, type, key, key, metadata);
    }

    private JsonNode seed() throws Exception {
        try (var input = new ClassPathResource("product-structure-seed.json").getInputStream()) {
            return json.readTree(input);
        }
    }

    @Test
    void bootstrapPreservesProductsAndCreatesRepairedProductStructure() throws Exception {
        CurrentUser actor = createActor("ADMIN");
        String org = actor.orgId();
        JsonNode seed = seed();
        List<String> productOrder = new ArrayList<>();
        for (JsonNode item : seed.path("productOrder")) productOrder.add(item.asText());
        int lineCount = 0;
        int groupCount = 0;
        for (int index = 0; index < productOrder.size(); index++) {
            String code = productOrder.get(index);
            ObjectNodeBuilder attributes = new ObjectNodeBuilder()
                    .put("productTier", "基础产品")
                    .put("productLine", "存款")
                    .put("productGroup", "对公存款")
                    .put("parentName", "对公存款");
            if (index < 2) attributes.put("remarks", "由「增信方式」「币种」「用途」「不存在的条件」等实例化不同的可售产品");
            insertAsset(org, "PRODUCT", code, "产品 " + (index + 1), 3, attributes.map);
        }
        assertEquals(36, productOrder.size());
        String previousBaseline = jdbc.queryForObject("SELECT current_baseline_id FROM eam_org_scope WHERE org_id = ?", String.class, org);

        var preview = structures.bootstrap(actor, true);
        assertTrue(preview.dryRun());
        assertFalse(preview.applied());
        assertFalse(preview.alreadyInitialized());
        assertEquals(388, preview.assets());
        assertEquals(25, preview.categories());
        assertEquals(74, preview.components());
        assertEquals(262, preview.conditions());
        assertEquals(27, preview.infos());
        assertEquals(56, preview.treeRelations());
        assertEquals(267, preview.productComponents());
        assertEquals(262, preview.componentConditions());
        assertEquals(972, preview.productInfos());
        assertEquals(6, preview.conditionConfigurations());
        assertEquals(1563, preview.relations());
        assertEquals(2, preview.repairs().size());
        assertTrue(preview.repairs().stream().anyMatch(item -> item.contains("成员企业增信组件")));
        assertEquals(previousBaseline, jdbc.queryForObject("SELECT current_baseline_id FROM eam_org_scope WHERE org_id = ?", String.class, org));
        assertEquals(36, jdbc.queryForObject("SELECT COUNT(*) FROM eam_asset WHERE org_id = ?", Integer.class, org));

        var result = structures.bootstrap(actor, false);
        assertTrue(result.applied());
        assertFalse(result.alreadyInitialized());
        assertTrue(result.baselineId() != null && !result.baselineId().equals(previousBaseline));
        assertEquals(previousBaseline, result.previousBaselineId());
        assertEquals(388, result.assets());
        assertEquals(36 + 388, jdbc.queryForObject("SELECT COUNT(*) FROM eam_asset WHERE org_id = ?", Integer.class, org));
        assertEquals(36, jdbc.queryForObject("SELECT COUNT(*) FROM eam_baseline_member WHERE org_id = ? AND baseline_id = ?",
                Integer.class, org, previousBaseline));
        assertEquals(424, jdbc.queryForObject("SELECT COUNT(*) FROM eam_baseline_member WHERE org_id = ? AND baseline_id = ?",
                Integer.class, org, result.baselineId()));
        assertEquals(1563, jdbc.queryForObject("""
                SELECT COUNT(*) FROM eam_relation_version r
                JOIN eam_baseline_member m ON m.org_id = r.org_id AND m.baseline_id = ?
                    AND m.asset_id = r.source_id AND m.version_number = r.source_version
                WHERE r.org_id = ?
                """, Integer.class, result.baselineId(), org));
        assertEquals(267, jdbc.queryForObject("""
                SELECT COUNT(*) FROM eam_relation_version r
                JOIN eam_baseline_member m ON m.org_id = r.org_id AND m.baseline_id = ?
                    AND m.asset_id = r.source_id AND m.version_number = r.source_version
                WHERE r.org_id = ? AND r.relation_type = 'USES_COMPONENT'
                """, Integer.class, result.baselineId(), org));
        assertEquals(0, jdbc.queryForObject("""
                SELECT COUNT(*) FROM eam_relation_version r
                JOIN eam_baseline_member m ON m.org_id = r.org_id AND m.baseline_id = ?
                    AND m.asset_id = r.source_id AND m.version_number = r.source_version
                WHERE r.org_id = ? AND r.relation_type = 'USES_COMPONENT' AND r.source_version <> 3
                """, Integer.class, result.baselineId(), org));

        var view = structures.structure(actor, null);
        assertEquals(result.baselineId(), view.baselineId());
        assertEquals(25, view.categories().size());
        assertEquals(74, view.components().size());
        assertEquals(262, view.conditions().size());
        assertEquals(27, view.infos().size());
        assertEquals(267, view.productComponents().size());
        assertEquals(262, view.componentConditions().size());
        assertEquals(972, view.productInfos().size());
        assertEquals(6, view.conditionConfigurations().size());
        assertEquals(36, view.productOrder().size());
        assertTrue(view.conditionConfigurations().stream().allMatch(item -> "legacy_remarks".equals(item.metadata().path("source").asText())));
        assertTrue(view.productComponents().stream().anyMatch(item -> item.targetName().equals("成员企业增信组件")
                && item.sourceName().equals("产品 1")));

        var repeat = structures.bootstrap(actor, false);
        assertTrue(repeat.alreadyInitialized());
        assertFalse(repeat.applied());
        assertEquals(result.baselineId(), repeat.baselineId());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM eam_baseline WHERE org_id = ?", Integer.class, org));
        assertEquals(1563, repeat.relations());
    }

    @Test
    void productCompositionOnlyRewritesConfiguredStructureAndEnforcesComponentConditions() {
        CurrentUser actor = createActor("DESIGNER");
        String org = actor.orgId();
        String product = insertAsset(org, "PRODUCT", "PRD-TEST", "测试产品", 2,
                Map.of("productTier", "基础产品", "productLine", "存款", "productGroup", "对公存款"));
        String componentOne = insertAsset(org, "PRODUCT_COMPONENT", "PC-TEST-ONE", "测试组件一", 1,
                Map.of("purpose", "测试用途", "definition", "测试定义", "scope", "测试范围"));
        String componentTwo = insertAsset(org, "PRODUCT_COMPONENT", "PC-TEST-TWO", "测试组件二", 1,
                Map.of("purpose", "测试用途", "definition", "测试定义", "scope", "测试范围"));
        String conditionOne = insertAsset(org, "PRODUCT_CONDITION", "PCD-TEST-ONE", "测试条件一", 1,
                Map.of("valueType", "1-列表", "purpose", "测试"));
        String conditionTwo = insertAsset(org, "PRODUCT_CONDITION", "PCD-TEST-TWO", "测试条件二", 1,
                Map.of("valueType", "1-列表", "purpose", "测试"));
        String info = insertAsset(org, "PRODUCT_INFO", "PI-TEST-ONE", "测试信息", 1,
                Map.of("infoType", "产品属性", "valueType", "5-单一值"));
        insertRelation(org, componentOne, 1, conditionOne, "HAS_CONDITION", "has_condition", null);
        insertRelation(org, componentTwo, 1, conditionTwo, "HAS_CONDITION", "has_condition", null);
        insertRelation(org, product, 2, info, "RELATES_TO", "relates_to", null);

        var draft = modeling.create(actor, new Modeling.NewDraft(product, null, null, null, null, null, null));
        var invalid = new ProductStructureService.CompositionRequest(1, List.of(componentOne), List.of(info),
                List.of(new ProductStructureService.ConditionConfig(conditionTwo, "X", false, false, "manual", null)));
        var error = assertThrows(ResponseStatusException.class, () -> structures.updateComposition(actor, draft.id(), invalid));
        assertEquals(422, error.getStatusCode().value());

        var valid = new ProductStructureService.CompositionRequest(draft.revision(), List.of(componentOne), List.of(info),
                List.of(new ProductStructureService.ConditionConfig(conditionOne, "CNY", true, true, "manual", "确认")));
        var updated = structures.updateComposition(actor, draft.id(), valid);
        assertEquals(2, updated.revision());
        assertEquals(4, updated.relations().size());
        assertTrue(updated.relations().stream().anyMatch(item -> "RELATES_TO".equals(item.type())));
        var config = updated.relations().stream().filter(item -> "CONFIGURES_CONDITION".equals(item.type())).findFirst().orElseThrow();
        assertTrue(config.metadataJson().contains("\"value\":\"CNY\""));
        assertTrue(config.metadataJson().contains("\"override\":true"));

        var cleared = structures.updateComposition(actor, draft.id(),
                new ProductStructureService.CompositionRequest(updated.revision(), List.of(componentTwo), List.of(), List.of()));
        assertEquals(3, cleared.revision());
        assertEquals(2, cleared.relations().size());
        assertTrue(cleared.relations().stream().anyMatch(item -> "USES_COMPONENT".equals(item.type())
                && item.targetId().equals(componentTwo)));
        assertTrue(cleared.relations().stream().anyMatch(item -> "RELATES_TO".equals(item.type())));
        assertFalse(cleared.relations().stream().anyMatch(item -> "HAS_INFO".equals(item.type())));

        var componentDraft = modeling.create(actor, new Modeling.NewDraft(componentOne, null, null, null, null, null, null));
        var wrongType = assertThrows(ResponseStatusException.class, () -> structures.updateComposition(actor, componentDraft.id(),
                new ProductStructureService.CompositionRequest(1, List.of(componentOne), List.of(), List.of())));
        assertEquals(422, wrongType.getStatusCode().value());
        var conditions = structures.updateComponentConditions(actor, componentDraft.id(),
                new ProductStructureService.ComponentConditionsRequest(1, List.of(conditionTwo)));
        assertEquals(2, conditions.revision());
        assertTrue(conditions.relations().stream().anyMatch(item -> "HAS_CONDITION".equals(item.type())
                && item.targetId().equals(conditionTwo)));
        assertFalse(conditions.relations().stream().anyMatch(item -> "HAS_CONDITION".equals(item.type())
                && item.targetId().equals(conditionOne)));

        CurrentUser viewer = new CurrentUser("viewer", "viewer", "Viewer", "VIEWER", org);
        var forbidden = assertThrows(ResponseStatusException.class, () -> structures.updateComposition(viewer, draft.id(),
                new ProductStructureService.CompositionRequest(2, List.of(), List.of(), List.of())));
        assertEquals(403, forbidden.getStatusCode().value());
    }

    private static final class ObjectNodeBuilder {
        final Map<String, Object> map = new LinkedHashMap<>();

        ObjectNodeBuilder put(String key, Object value) {
            map.put(key, value);
            return this;
        }
    }
}
