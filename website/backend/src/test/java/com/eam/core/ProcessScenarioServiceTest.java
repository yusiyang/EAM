package com.eam.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eam.security.Access.CurrentUser;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:eam-process-scenario-test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "eam.demo.enabled=true",
        "eam.demo.password=local-test-password",
        "eam.bootstrap.username=admin",
        "eam.bootstrap.password=local-test-password",
        "eam.bootstrap.org-id=process-scenario-org"
})
class ProcessScenarioServiceTest {
    private static final String ORG = "process-scenario-org";
    private static final String CURRENT = "scenario-base-2";
    private static final String HISTORICAL = "scenario-base-1";
    private static final String TOPIC = "测试场景";

    @Autowired ProcessScenarioService service;
    @Autowired JdbcTemplate jdbc;

    private CurrentUser admin;
    private OffsetDateTime ts;

    @BeforeEach
    void setUp() {
        ts = OffsetDateTime.now();
        String adminId = jdbc.queryForObject("SELECT id FROM eam_user WHERE org_id = ? AND username = 'admin'", String.class, ORG);
        admin = new CurrentUser(adminId, "admin", "Administrator", "ADMIN", ORG);
        jdbc.update("DELETE FROM eam_process_diagram WHERE org_id = ?", ORG);
        jdbc.update("DELETE FROM eam_source_file WHERE org_id = ?", ORG);
        jdbc.update("DELETE FROM eam_import_batch WHERE org_id = ?", ORG);
        jdbc.update("DELETE FROM eam_relation_version WHERE org_id = ?", ORG);
        jdbc.update("DELETE FROM eam_baseline_member WHERE org_id = ?", ORG);
        jdbc.update("DELETE FROM eam_asset_version WHERE org_id = ?", ORG);
        jdbc.update("DELETE FROM eam_asset WHERE org_id = ?", ORG);
        jdbc.update("UPDATE eam_org_scope SET current_baseline_id = NULL WHERE org_id = ?", ORG);
        jdbc.update("UPDATE eam_baseline SET previous_id = NULL WHERE org_id = ?", ORG);
        jdbc.update("DELETE FROM eam_baseline WHERE org_id = ?", ORG);

        jdbc.update("INSERT INTO eam_baseline (id, org_id, sequence_number, previous_id, created_at) VALUES (?, ?, 1, NULL, ?)", HISTORICAL, ORG, ts);
        jdbc.update("INSERT INTO eam_baseline (id, org_id, sequence_number, previous_id, created_at) VALUES (?, ?, 2, ?, ?)", CURRENT, ORG, HISTORICAL, ts);
        jdbc.update("UPDATE eam_org_scope SET current_baseline_id = ? WHERE org_id = ?", CURRENT, ORG);

        asset("l2-1", "VS-TEST-01", "测试价值流", "PROCESS",
                "{\"topic\":\"测试场景\",\"level\":\"L2\",\"processKind\":\"VALUE_STREAM\",\"orderNo\":\"1\","
                        + "\"domainName\":\"测试场景\",\"streamCode\":\"/\",\"standardCode\":\"VS-TEST-01\",\"purpose\":\"价值流目的\"}");
        asset("l2-2", "VS-TEST-02", "另一价值流", "PROCESS",
                "{\"topic\":\"测试场景\",\"level\":\"L2\",\"processKind\":\"VALUE_STREAM\",\"orderNo\":\"2\","
                        + "\"domainName\":\"测试场景\",\"standardCode\":\"VS-TEST-02\"}");
        asset("l3-1", "VS-TEST-01-01-01", "有图活动", "PROCESS",
                "{\"topic\":\"测试场景\",\"level\":\"L3\",\"processKind\":\"ACTIVITY\",\"orderNo\":\"1-1-1\","
                        + "\"domainName\":\"测试场景\",\"valueStreamCode\":\"VS-TEST-01\",\"valueStreamName\":\"测试价值流\","
                        + "\"verb\":\"测试\",\"definition\":\"活动定义\",\"flow\":{\"nodes\":[{\"id\":\"n1\"}],\"edges\":[{\"id\":\"e1\"}]}}");
        asset("l3-2", "VS-TEST-01-01-02", "无图活动", "PROCESS",
                "{\"topic\":\"测试场景\",\"level\":\"L3\",\"processKind\":\"ACTIVITY\",\"orderNo\":\"1-1-2\","
                        + "\"domainName\":\"测试场景\",\"valueStreamCode\":\"VS-TEST-01\",\"valueStreamName\":\"测试价值流\"}");
        asset("l3-dirty", "01-99", "动宾结构\n《价值流清单》活动名单", "PROCESS",
                "{\"topic\":\"测试场景\",\"level\":\"L3\",\"processKind\":\"ACTIVITY\",\"orderNo\":null,"
                        + "\"domainName\":\"测试场景\",\"valueStreamCode\":\"VS-TEST-01\"}");
        asset("l4-1", "TASK-1", "测试任务", "PROCESS",
                "{\"topic\":\"测试场景\",\"level\":\"L4\",\"processKind\":\"TASK\",\"orderNo\":\"1-1-1-1\","
                        + "\"flowName\":\"测试任务\",\"pds\":\"任务目的\",\"businessRole\":\"测试岗\",\"operationMode\":\"人工\","
                        + "\"primaryEntity\":\"申请\",\"inputInfo\":\"不应出现在目录投影\"}");
        asset("dom-1", "DOM-TEST", "测试场景", "DOMAIN",
                "{\"topic\":\"测试场景\",\"domainLevelName\":\"业务领域\",\"serviceClass\":\"运营支持\",\"definition\":\"领域定义\"}");
        asset("dom-dirty", "DOM-OLD", "当前已确认的业务领域名称", "DOMAIN",
                "{\"topic\":\"测试场景\",\"domainLevelName\":\"业务领域层级\",\"definition\":\"填写领域定义\"}");
        asset("role-1", "ROLE-1", "测试岗", "BUSINESS_ROLE",
                "{\"topic\":\"测试场景\",\"domainName\":\"测试场景\",\"purpose\":\"角色目的\",\"definition\":\"角色定义\",\"scope\":\"不裁剪\"}");
        asset("role-dirty", "ROLE-2", "填写角色名称", "BUSINESS_ROLE",
                "{\"topic\":\"测试场景\",\"domainName\":\"测试场景\",\"purpose\":\"p\"}");

        // 旧导入留下的错误关系边：L3 指向另一条价值流，业务归属应以 L3 属性为准。
        jdbc.update("""
                INSERT INTO eam_relation_version (id, org_id, source_id, source_version, target_id, relation_type, relation_key, raw_type)
                VALUES ('rel-wrong', ?, 'l3-1', 1, 'l2-2', 'PART_OF', 'part_of', 'PART_OF')
                """, ORG);
        jdbc.update("""
                INSERT INTO eam_process_diagram (id, org_id, asset_id, topic, title, source_file_id, source_file_name,
                    relative_path, slide_no, page_kind, width, height, flow_json, created_at, updated_at)
                VALUES ('diag-1', ?, 'l3-1', ?, '有图活动-1', 'file-1', '2.11活动任务图_测试场景.pptx', '07-测试场景/2.11.pptx',
                    1, 'ACTIVITY_TASK_CHART', 1280, 720, '{"nodes":[],"edges":[]}', ?, ?)
                """, ORG, TOPIC, ts, ts);
        jdbc.update("""
                INSERT INTO eam_process_diagram (id, org_id, asset_id, topic, title, source_file_id, source_file_name,
                    relative_path, slide_no, page_kind, width, height, flow_json, created_at, updated_at)
                VALUES ('diag-2', ?, 'l3-1', ?, '有图活动-2', 'file-1', '2.11活动任务图_测试场景.pptx', '07-测试场景/2.11.pptx',
                    2, 'ACTIVITY_TASK_CHART', 1280, 720, '{"nodes":[],"edges":[]}', ?, ?)
                """, ORG, TOPIC, ts, ts);
        jdbc.update("""
                INSERT INTO eam_import_batch (id, org_id, source_set, package_version, mode, topic, scope_key, reason,
                    creator_id, state, phase, revision, file_count, slide_count, sheet_count, item_count, link_count,
                    issue_count, error_count, published_baseline_id, created_at, updated_at)
                VALUES ('batch-1', ?, '高阶模型', 'V0.71', 'UPDATE', NULL, '', 'test', ?, 'PUBLISHED', 'DONE', 1,
                    0, 0, 0, 0, 0, 0, 0, ?, ?, ?)
                """, ORG, admin.id(), CURRENT, ts, ts);
        jdbc.update("""
                INSERT INTO eam_source_file (id, org_id, batch_id, relative_path, file_name, sha256, size_bytes,
                    media_kind, storage_key, topic, state, created_at)
                VALUES ('file-1', ?, 'batch-1', '07-测试场景/2.4业务领域清单_测试场景.xlsx',
                    '2.4业务领域清单_测试场景.xlsx', 'sha', 10, 'xlsx', 'key', ?, 'PARSED', ?)
                """, ORG, TOPIC, ts);
    }

    private void asset(String id, String code, String name, String type, String attrs) {
        jdbc.update("INSERT INTO eam_asset (id, org_id, domain, asset_type, code, current_version) VALUES (?, ?, 'BUSINESS', ?, ?, 1)",
                id, ORG, type, code);
        jdbc.update("""
                INSERT INTO eam_asset_version (org_id, asset_id, version_number, asset_name, status, attributes_json, created_at)
                VALUES (?, ?, 1, ?, 'ACTIVE', ?, ?)
                """, ORG, id, name, attrs, ts);
        jdbc.update("INSERT INTO eam_baseline_member (org_id, baseline_id, asset_id, version_number) VALUES (?, ?, ?, 1)",
                ORG, CURRENT, id);
        jdbc.update("INSERT INTO eam_baseline_member (org_id, baseline_id, asset_id, version_number) VALUES (?, ?, ?, 1)",
                ORG, HISTORICAL, id);
    }

    @Test
    @SuppressWarnings("unchecked")
    void summarizesCleanScenarioAndIsolatesDiagramsByBaseline() {
        Map<String, Object> current = service.scenarios(admin, null);
        assertThat(current.get("baselineId")).isEqualTo(CURRENT);
        assertThat(current.get("current")).isEqualTo(true);
        assertThat(current.get("historical")).isEqualTo(false);
        List<Map<String, Object>> scenarios = (List<Map<String, Object>>) current.get("scenarios");
        assertThat(scenarios).hasSize(1);
        Map<String, Object> item = scenarios.get(0);
        assertThat(item)
                .containsEntry("topic", TOPIC)
                .containsEntry("order", "07")
                .containsEntry("valueStreams", 2)
                .containsEntry("activities", 2)
                .containsEntry("tasks", 1)
                .containsEntry("roles", 1)
                .containsEntry("diagrams", 2)
                .containsEntry("coveredActivities", 1)
                .containsEntry("missingDiagramActivities", 1);
        Map<String, Object> totals = (Map<String, Object>) current.get("totals");
        assertThat(totals).containsEntry("scenarios", 1).containsEntry("activities", 2).containsEntry("tasks", 1);

        Map<String, Object> historical = service.scenarios(admin, HISTORICAL);
        assertThat(historical.get("current")).isEqualTo(false);
        assertThat(historical.get("historical")).isEqualTo(true);
        Map<String, Object> old = ((List<Map<String, Object>>) historical.get("scenarios")).get(0);
        assertThat(old.get("order")).isNull();
        assertThat(old.get("diagrams")).isNull();
        assertThat(old.get("coveredActivities")).isNull();
        assertThat(old.get("activities")).isEqualTo(2);
    }

    @Test
    @SuppressWarnings("unchecked")
    void buildsScenarioDetailWithStructuralParentsAndSlimViews() {
        Map<String, Object> detail = service.scenario(admin, null, TOPIC);
        assertThat(detail)
                .containsEntry("topic", TOPIC)
                .containsEntry("order", "07")
                .containsEntry("current", true)
                .containsEntry("historical", false);
        CoreData.Asset domain = (CoreData.Asset) detail.get("domain");
        assertThat(domain.id()).isEqualTo("dom-1");
        assertThat(domain.name()).isEqualTo(TOPIC);

        List<CoreData.Asset> streams = (List<CoreData.Asset>) detail.get("valueStreams");
        assertThat(streams).extracting(CoreData.Asset::id).containsExactly("l2-1", "l2-2");

        List<CoreData.Asset> activities = (List<CoreData.Asset>) detail.get("activities");
        assertThat(activities).extracting(CoreData.Asset::id).containsExactly("l3-1", "l3-2");
        JsonNode firstAttrs = activities.get(0).attributes();
        assertThat(firstAttrs.path("valueStreamId").asText()).isEqualTo("l2-1");
        assertThat(firstAttrs.path("hasModelDiagram").asBoolean()).isTrue();
        assertThat(firstAttrs.path("diagramCount").asInt()).isEqualTo(2);
        assertThat(firstAttrs.has("flow")).isFalse();
        JsonNode secondAttrs = activities.get(1).attributes();
        assertThat(secondAttrs.path("valueStreamId").asText()).isEqualTo("l2-1");
        assertThat(secondAttrs.path("hasModelDiagram").asBoolean()).isFalse();
        assertThat(secondAttrs.path("diagramCount").asInt()).isZero();

        List<CoreData.Asset> tasks = (List<CoreData.Asset>) detail.get("tasks");
        assertThat(tasks).hasSize(1);
        JsonNode taskAttrs = tasks.get(0).attributes();
        assertThat(taskAttrs.path("parentId").asText()).isEqualTo("l3-1");
        assertThat(taskAttrs.path("flowName").asText()).isEqualTo("测试任务");
        assertThat(taskAttrs.has("inputInfo")).isFalse();

        List<CoreData.Asset> roles = (List<CoreData.Asset>) detail.get("roles");
        assertThat(roles).extracting(CoreData.Asset::id).containsExactly("role-1");
        JsonNode roleAttrs = roles.get(0).attributes();
        assertThat(roleAttrs.path("purpose").asText()).isEqualTo("角色目的");
        assertThat(roleAttrs.has("scope")).isFalse();

        Map<String, Object> diagram = (Map<String, Object>) detail.get("diagram");
        assertThat(diagram).containsEntry("available", true).containsEntry("total", 2)
                .containsEntry("coveredActivities", 1).containsEntry("missingActivities", 1);

        Map<String, Object> historical = service.scenario(admin, HISTORICAL, TOPIC);
        Map<String, Object> oldDiagram = (Map<String, Object>) historical.get("diagram");
        assertThat(oldDiagram).containsEntry("available", false).containsEntry("total", null);
        List<CoreData.Asset> oldActivities = (List<CoreData.Asset>) historical.get("activities");
        JsonNode oldAttrs = oldActivities.get(0).attributes();
        assertThat(oldAttrs.has("diagramCount")).isFalse();
        assertThat(oldAttrs.path("hasModelDiagram").asBoolean()).isTrue();
    }

    @Test
    void returnsFullBaselineAwareAssetAndRejectsUnknownBaseline() {
        CoreData.Asset asset = service.asset(admin, null, "l3-1");
        assertThat(asset.name()).isEqualTo("有图活动");
        assertThat(asset.attributes().path("definition").asText()).isEqualTo("活动定义");
        assertThat(asset.attributes().path("flow").path("nodes")).hasSize(1);

        CoreData.Asset old = service.asset(admin, HISTORICAL, "l3-1");
        assertThat(old.attributes().path("topic").asText()).isEqualTo(TOPIC);

        assertThatThrownBy(() -> service.asset(admin, "missing-baseline", "l3-1"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Baseline not found");
    }

    @Test
    @SuppressWarnings("unchecked")
    void handlesPaddedTopicAndValueStreamReferencesAndRelationFallbacks() {
        asset("l2-pad", "VS-TEST-03", "填充价值流", "PROCESS",
                "{\"topic\":\" 测试场景 \",\"level\":\"L2\",\"processKind\":\"VALUE_STREAM\",\"orderNo\":\"3\","
                        + "\"domainName\":\"测试场景\",\"standardCode\":\"VS-TEST-03\"}");
        asset("l3-pad", "VS-TEST-01-02-01", "带空格引用活动", "PROCESS",
                "{\"topic\":\"测试场景\",\"level\":\"L3\",\"processKind\":\"ACTIVITY\",\"orderNo\":\"1-2-1\","
                        + "\"domainName\":\"测试场景\",\"valueStreamCode\":\" VS-TEST-02 \"}");
        asset("l3-fallback", "VS-TEST-01-02-02", "关系边兜底活动", "PROCESS",
                "{\"topic\":\"测试场景\",\"level\":\"L3\",\"processKind\":\"ACTIVITY\",\"orderNo\":\"1-2-2\","
                        + "\"domainName\":\"测试场景\",\"valueStreamCode\":\"VS-UNKNOWN\"}");
        asset("l4-fallback", "TASK-2", "关系边兜底任务", "PROCESS",
                "{\"topic\":\"测试场景\",\"level\":\"L4\",\"processKind\":\"TASK\",\"orderNo\":\"9-9-9-1\","
                        + "\"flowName\":\"关系边兜底任务\"}");
        asset("role-pad", "ROLE-3", "填充角色", "BUSINESS_ROLE",
                "{\"topic\":\" 测试场景 \",\"domainName\":\"测试场景 \",\"purpose\":\"p\",\"definition\":\"d\"}");
        jdbc.update("""
                INSERT INTO eam_relation_version (id, org_id, source_id, source_version, target_id, relation_type, relation_key, raw_type)
                VALUES ('rel-fallback', ?, 'l3-fallback', 1, 'l2-2', 'PART_OF', 'part_of', 'PART_OF')
                """, ORG);
        jdbc.update("""
                INSERT INTO eam_relation_version (id, org_id, source_id, source_version, target_id, relation_type, relation_key, raw_type)
                VALUES ('rel-task-fallback', ?, 'l4-fallback', 1, 'l3-fallback', 'PART_OF', 'part_of', 'PART_OF')
                """, ORG);

        Map<String, Object> current = service.scenarios(admin, null);
        List<Map<String, Object>> scenarios = (List<Map<String, Object>>) current.get("scenarios");
        assertThat(scenarios).hasSize(1);
        assertThat(scenarios.get(0))
                .containsEntry("valueStreams", 3)
                .containsEntry("activities", 4)
                .containsEntry("tasks", 2)
                .containsEntry("roles", 2);

        Map<String, Object> detail = service.scenario(admin, null, " 测试场景 ");
        assertThat(detail).containsEntry("topic", TOPIC).containsEntry("order", "07");
        List<CoreData.Asset> streams = (List<CoreData.Asset>) detail.get("valueStreams");
        assertThat(streams).extracting(CoreData.Asset::id).containsExactly("l2-1", "l2-2", "l2-pad");
        List<CoreData.Asset> activities = (List<CoreData.Asset>) detail.get("activities");
        assertThat(activities).extracting(CoreData.Asset::id).containsExactly("l3-1", "l3-2", "l3-pad", "l3-fallback");
        assertThat(activities.get(2).attributes().path("valueStreamId").asText()).isEqualTo("l2-2");
        assertThat(activities.get(3).attributes().path("valueStreamId").asText()).isEqualTo("l2-2");
        List<CoreData.Asset> tasks = (List<CoreData.Asset>) detail.get("tasks");
        assertThat(tasks).hasSize(2);
        CoreData.Asset fallbackTask = tasks.stream().filter((task) -> task.id().equals("l4-fallback")).findFirst().orElseThrow();
        assertThat(fallbackTask.attributes().path("parentId").asText()).isEqualTo("l3-fallback");
        List<CoreData.Asset> roles = (List<CoreData.Asset>) detail.get("roles");
        assertThat(roles).hasSize(2);
        Map<String, Object> diagram = (Map<String, Object>) detail.get("diagram");
        assertThat(diagram).containsEntry("total", 2).containsEntry("coveredActivities", 1).containsEntry("missingActivities", 3);
    }

    @Test
    void validatesScenarioRequestAndBaselineParameters() {
        assertThatThrownBy(() -> service.scenario(admin, null, "  "))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("topic");
        assertThatThrownBy(() -> service.scenario(admin, null, "x".repeat(201)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("topic");
        assertThatThrownBy(() -> service.scenarios(admin, "bad id"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Invalid baselineId");
        assertThatThrownBy(() -> service.scenarios(admin, "missing-baseline"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Baseline not found");
        assertThatThrownBy(() -> service.asset(admin, null, "missing-asset"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Asset not found");

        Map<String, Object> empty = service.scenario(admin, null, "不存在的场景");
        assertThat(empty).containsEntry("topic", "不存在的场景");
        assertThat((List<?>) empty.get("activities")).isEmpty();
        assertThat((List<?>) empty.get("roles")).isEmpty();
        assertThat((List<?>) empty.get("tasks")).isEmpty();
    }
}
