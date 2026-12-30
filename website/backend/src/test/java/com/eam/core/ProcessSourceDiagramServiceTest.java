package com.eam.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.eam.security.Access.CurrentUser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:process-source;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
class ProcessSourceDiagramServiceTest {
    @Autowired ProcessSourceDiagramService sources;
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
        String baseline = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO eam_baseline(id, org_id, sequence_number, previous_id, created_at) VALUES (?, ?, 1, NULL, ?)",
                baseline, org, OffsetDateTime.now());
        jdbc.update("UPDATE eam_org_scope SET current_baseline_id = ? WHERE org_id = ?", baseline, org);
        return new CurrentUser(userId, "user-" + suffix, "Test " + role, role, org);
    }

    private String insertAsset(String org, String type, String code, String name, Object attributes) throws Exception {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO eam_asset(id, org_id, domain, asset_type, code, current_version) VALUES (?, ?, 'BUSINESS', ?, ?, 1)",
                id, org, type, code);
        jdbc.update("""
                INSERT INTO eam_asset_version(org_id, asset_id, version_number, asset_name, status, attributes_json, created_at)
                VALUES (?, ?, 1, ?, 'ACTIVE', ?, ?)
                """, org, id, name, json.writeValueAsString(attributes), OffsetDateTime.now());
        jdbc.update("INSERT INTO eam_baseline_member(org_id, baseline_id, asset_id, version_number) VALUES (?, (SELECT current_baseline_id FROM eam_org_scope WHERE org_id = ?), ?, 1)",
                org, org, id);
        return id;
    }

    private String activity(CurrentUser actor, String name) throws Exception {
        Map<String, Object> attrs = new LinkedHashMap<>();
        attrs.put("level", "L3");
        attrs.put("processKind", "ACTIVITY");
        attrs.put("topic", "测试领域");
        attrs.put("orderNo", "1-1-1");
        attrs.put("valueStreamCode", "VS-TEST");
        attrs.put("valueStreamName", "测试价值流");
        return insertAsset(actor.orgId(), "PROCESS", "ACT-" + UUID.randomUUID().toString().substring(0, 8), name, attrs);
    }

    private JsonNode flow(String title) {
        ObjectNode flow = json.createObjectNode();
        flow.put("title", title);
        flow.put("width", 920);
        flow.put("height", 150);
        ObjectNode lane = flow.putArray("lanes").addObject();
        lane.put("id", "lane-1");
        lane.put("name", "主责角色");
        lane.put("x", 0);
        lane.put("y", 0);
        lane.put("w", 920);
        lane.put("h", 150);
        for (String[] item : new String[][] {
                {"n1", "start", "开始", "20"},
                {"n2", "task", "处理", "220"},
                {"n3", "end", "结束", "520"}}) {
            ObjectNode node = flow.withArray("nodes").addObject();
            node.put("id", item[0]);
            node.put("type", item[1]);
            node.put("name", item[2]);
            node.put("x", Integer.parseInt(item[3]));
            node.put("y", 50);
            node.put("w", 120);
            node.put("h", 44);
            node.put("laneId", "lane-1");
        }
        ObjectNode e1 = flow.withArray("edges").addObject();
        e1.put("id", "e1");
        e1.put("from", "n1");
        e1.put("to", "n2");
        ObjectNode e2 = flow.withArray("edges").addObject();
        e2.put("id", "e2");
        e2.put("from", "n2");
        e2.put("to", "n3");
        return flow;
    }

    private ProcessSourceDiagramService.SaveRequest flowRequest(String title) {
        return new ProcessSourceDiagramService.SaveRequest(title, "draw", "flow", null, "直接绘制",
                null, null, flow(title), "首次创建", null, null);
    }

    private String attachment(CurrentUser actor, String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO eam_attachment(id, org_id, owner_id, file_name, media_type, size_bytes, sha256, created_at)
                VALUES (?, ?, ?, ?, 'image/png', 120, ?, ?)
                """, id, actor.orgId(), actor.id(), name, "0".repeat(64), OffsetDateTime.now());
        return id;
    }

    @Test
    void createsVersionsRenamesAndRetiresSourceDiagrams() throws Exception {
        CurrentUser actor = createActor("DESIGNER");
        String assetId = activity(actor, "客户开户");

        ProcessSourceDiagramService.SourceDocumentView created = sources.create(actor, assetId, flowRequest("开户源图"));
        assertEquals("DRAW", created.origin());
        assertEquals("FLOW", created.contentKind());
        assertEquals(1, created.version());
        assertTrue(created.effective());
        assertNotNull(created.bpmn());
        assertFalse(created.bpmn().path("nodes").isEmpty());

        ProcessSourceDiagramService.SourceDocumentView versioned = sources.addVersion(actor, created.id(),
                new ProcessSourceDiagramService.VersionRequest("upload", "flow", null, "开户源图-v2.json",
                        null, null, flow("开户源图 v2"), "更新流程"));
        assertEquals(2, versioned.version());
        assertEquals("UPLOAD", versioned.origin());
        assertEquals("开户源图-v2.json", versioned.fileName());
        List<ProcessSourceDiagramService.SourceVersionView> history = sources.versions(actor, created.id());
        assertEquals(2, history.size());
        assertEquals(2, history.get(0).version());
        assertEquals("更新流程", history.get(0).changeNote());

        ProcessSourceDiagramService.SourceDocumentView renamed = sources.patchTitle(actor, created.id(),
                new ProcessSourceDiagramService.TitleRequest("开户源图（修订）"));
        assertEquals("开户源图（修订）", renamed.title());
        assertEquals(2, renamed.version());

        ProcessSourceDiagramService.SourceDocumentView retired = sources.retire(actor, created.id());
        assertEquals("RETIRED", retired.status());
        assertFalse(retired.effective());
        assertEquals(0, sources.sourceCountsByAsset(actor.orgId()).getOrDefault(assetId, 0));
        assertTrue(sources.merged(actor, assetId).stream().noneMatch(row -> "ACTIVE".equals(row.get("status"))
                && Boolean.TRUE.equals(row.get("managed"))));
        assertEquals("RETIRED", sources.retire(actor, created.id()).status());

        assertThrows(ResponseStatusException.class, () -> sources.addVersion(actor, created.id(),
                new ProcessSourceDiagramService.VersionRequest("draw", "flow", null, "直接绘制", null, null,
                        flow("不再允许"), null)));
    }

    @Test
    void imageVersionsUseAttachmentsAndValidateKinds() throws Exception {
        CurrentUser actor = createActor("ADMIN");
        String assetId = activity(actor, "影像采集");
        String first = attachment(actor, "第一版.png");
        String second = attachment(actor, "第二版.png");
        ProcessSourceDiagramService.SourceDocumentView created = sources.create(actor, assetId,
                new ProcessSourceDiagramService.SaveRequest("影像源图", "upload", "image", first, "第一版.png",
                        1200d, 800d, null, null, null, null));
        assertEquals("IMAGE", created.contentKind());
        assertEquals(first, created.attachmentId());
        assertEquals(first, sources.imageAttachmentId(actor, created.id()));
        CurrentUser outsider = createActor("VIEWER");
        assertThrows(ResponseStatusException.class, () -> sources.imageAttachmentId(outsider, created.id()));
        ProcessSourceDiagramService.SourceDocumentView versioned = sources.addVersion(actor, created.id(),
                new ProcessSourceDiagramService.VersionRequest("upload", "image", second, "第二版.png", 1200d, 800d,
                        null, "替换图片"));
        assertEquals(2, versioned.version());
        assertEquals(second, versioned.attachmentId());
        assertEquals(second, sources.imageAttachmentId(actor, created.id()));

        String pdf = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO eam_attachment(id, org_id, owner_id, file_name, media_type, size_bytes, sha256, created_at)
                VALUES (?, ?, ?, '文档.pdf', 'application/pdf', 120, ?, ?)
                """, pdf, actor.orgId(), actor.id(), "1".repeat(64), OffsetDateTime.now());
        ResponseStatusException invalid = assertThrows(ResponseStatusException.class, () -> sources.create(actor, assetId,
                new ProcessSourceDiagramService.SaveRequest("PDF", "upload", "image", pdf, "文档.pdf", null, null,
                        null, null, null, null)));
        assertEquals(415, invalid.getStatusCode().value());

        ResponseStatusException invalidFlow = assertThrows(ResponseStatusException.class, () -> sources.create(actor, assetId,
                new ProcessSourceDiagramService.SaveRequest("坏图", "draw", "flow", null, "直接绘制", null, null,
                        json.createObjectNode(), null, null, null)));
        assertEquals(422, invalidFlow.getStatusCode().value());
    }

    @Test
    void replacementHidesImportedSourceUntilRetiredAndIsIdempotentByLegacyId() throws Exception {
        CurrentUser actor = createActor("ADMIN");
        String assetId = activity(actor, "合同签署");
        String importId = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO eam_process_diagram(id, org_id, asset_id, topic, title, source_file_id, source_file_name,
                    slide_no, page_kind, width, height, flow_json, bpmn_json, created_at, updated_at)
                VALUES (?, ?, ?, '测试领域', '导入源图', ?, '合同签署.pptx', 1, 'SWIMLANE', 920, 150, ?, ?, ?, ?)
                """, importId, actor.orgId(), assetId, UUID.randomUUID().toString(), json.writeValueAsString(flow("导入")),
                json.writeValueAsString(flow("导入 BPMN")), OffsetDateTime.now(), OffsetDateTime.now());
        assertEquals(1, sources.sourceCountsByAsset(actor.orgId()).get(assetId));

        ProcessSourceDiagramService.SaveRequest replace = new ProcessSourceDiagramService.SaveRequest(
                "人工替代图", "draw", "flow", null, "直接绘制", null, null, flow("人工替代"), "替换导入图",
                importId, "local-replace-1");
        ProcessSourceDiagramService.SourceDocumentView created = sources.create(actor, assetId, replace);
        assertEquals(importId, created.replacesImportId());
        assertEquals("local-replace-1", created.legacyLocalId());
        assertEquals(created.id(), sources.create(actor, assetId, replace).id());
        assertEquals(1, sources.sourceCountsByAsset(actor.orgId()).get(assetId));

        List<Map<String, Object>> merged = sources.merged(actor, assetId);
        Map<String, Object> imported = merged.stream().filter(row -> importId.equals(row.get("id"))).findFirst().orElseThrow();
        assertEquals(false, imported.get("effective"));
        assertEquals(created.id(), imported.get("replacedById"));
        Map<String, Object> manual = merged.stream().filter(row -> created.id().equals(row.get("id"))).findFirst().orElseThrow();
        assertEquals(true, manual.get("effective"));
        assertEquals(true, manual.get("managed"));
        assertEquals(1, manual.get("version"));

        ResponseStatusException duplicate = assertThrows(ResponseStatusException.class, () -> sources.create(actor, assetId,
                new ProcessSourceDiagramService.SaveRequest("第二张替代", "draw", "flow", null, "直接绘制",
                        null, null, flow("第二张"), null, importId, null)));
        assertEquals(409, duplicate.getStatusCode().value());

        Map<String, Object> placeholder = new LinkedHashMap<>();
        placeholder.put("level", "L3");
        placeholder.put("processKind", "ACTIVITY");
        placeholder.put("topic", "测试领域");
        placeholder.put("orderNo", "");
        placeholder.put("valueStreamCode", "VS-TEST");
        placeholder.put("valueStreamName", "测试价值流");
        insertAsset(actor.orgId(), "PROCESS", "PLACEHOLDER-L3", "动宾结构\n《价值流清单》活动名单", placeholder);
        Map<String, Object> valueStream = new LinkedHashMap<>();
        valueStream.put("level", "L2");
        valueStream.put("processKind", "VALUE_STREAM");
        valueStream.put("topic", "测试领域");
        valueStream.put("orderNo", "1");
        insertAsset(actor.orgId(), "PROCESS", "PLACEHOLDER-L2", "价值流占位", valueStream);
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("level", "L4");
        task.put("processKind", "TASK");
        task.put("topic", "测试领域");
        task.put("orderNo", "1-1-1-4");
        task.put("businessRole", "主责角色");
        insertAsset(actor.orgId(), "PROCESS", "PLACEHOLDER-L4", "任务占位", task);
        assertEquals(1, sources.ledger(actor, "", "").size());

        List<ProcessSourceDiagramService.LedgerRow> ledger = sources.ledger(actor, "", "MANUAL");
        assertEquals(1, ledger.size());
        ProcessSourceDiagramService.LedgerRow ledgerRow = ledger.get(0);
        assertEquals(assetId, ledgerRow.assetId());
        assertEquals(0, ledgerRow.importedCount());
        assertEquals(1, ledgerRow.manualCount());
        assertEquals(1, ledgerRow.sourceCount());
        assertEquals(1, ledgerRow.replacedCount());
        assertFalse(ledgerRow.hasModelDiagram());
        assertEquals("MANUAL", ledgerRow.sourceStatus());
        assertEquals(0, sources.ledger(actor, "", "MISSING").size());
        assertEquals(1, sources.ledger(actor, "合同", "REPLACED").size());

        sources.retire(actor, created.id());
        assertEquals(1, sources.sourceCountsByAsset(actor.orgId()).get(assetId));
        Map<String, Object> restored = sources.merged(actor, assetId).stream()
                .filter(row -> importId.equals(row.get("id"))).findFirst().orElseThrow();
        assertEquals(true, restored.get("effective"));
        assertNull(restored.get("replacedById"));

        // A different activity cannot reuse the same legacy id for a second document.
        String otherAsset = activity(actor, "其他活动");
        ProcessSourceDiagramService.SourceDocumentView second = sources.create(actor, otherAsset,
                new ProcessSourceDiagramService.SaveRequest("另一张图", "draw", "flow", null, "直接绘制", null, null,
                        flow("另一张"), null, null, "local-replace-1"));
        assertEquals(created.id(), second.id());
    }

    @Test
    void flowDraftOnlyChangesFlowWithRevisionGuard() throws Exception {
        CurrentUser actor = createActor("DESIGNER");
        String assetId = activity(actor, "审批活动");
        Modeling.Draft draft = modeling.create(actor, new Modeling.NewDraft(assetId, null, null, null, null, null, null));
        Modeling.Draft updated = sources.saveFlowDraft(actor, draft.id(),
                new ProcessSourceDiagramService.FlowDraftRequest(draft.revision(), flow("模型图")));
        assertEquals(draft.revision() + 1, updated.revision());
        assertEquals("模型图", updated.attributes().path("flow").path("title").asText());
        assertEquals("ACTIVITY", updated.attributes().path("processKind").asText());

        ResponseStatusException stale = assertThrows(ResponseStatusException.class, () -> sources.saveFlowDraft(actor, draft.id(),
                new ProcessSourceDiagramService.FlowDraftRequest(draft.revision(), flow("过期修订"))));
        assertEquals(412, stale.getStatusCode().value());

        CurrentUser viewer = new CurrentUser(actor.id(), actor.username(), actor.displayName(), "VIEWER", actor.orgId());
        ResponseStatusException forbidden = assertThrows(ResponseStatusException.class, () -> sources.saveFlowDraft(viewer, draft.id(),
                new ProcessSourceDiagramService.FlowDraftRequest(updated.revision(), flow("无权"))));
        assertEquals(403, forbidden.getStatusCode().value());
    }
}
