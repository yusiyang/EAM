package com.eam.core;

import static com.eam.core.CoreData.error;

import com.eam.core.CoreData.Asset;
import com.eam.security.Access.CurrentUser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ProcessSourceDiagramService {
    private final CoreData data;
    private final JdbcTemplate jdbc;
    private final ProcessDiagramService diagrams;
    private final Modeling modeling;

    ProcessSourceDiagramService(CoreData data, ProcessDiagramService diagrams, Modeling modeling) {
        this.data = data;
        this.jdbc = data.jdbc;
        this.diagrams = diagrams;
        this.modeling = modeling;
    }

    record SaveRequest(String title, String mode, String kind, String attachmentId, String fileName,
                       Double width, Double height, JsonNode flow, String changeNote,
                       String replacesImportId, String legacyLocalId) {}

    record VersionRequest(String mode, String kind, String attachmentId, String fileName,
                          Double width, Double height, JsonNode flow, String changeNote) {}

    record TitleRequest(String title) {}

    record FlowDraftRequest(Integer revision, JsonNode flow) {}

    record SourceDocumentView(String id, String assetId, String title, String origin, String status,
                              boolean managed, int version, boolean effective,
                              String replacesImportId, String replacedById, String contentKind,
                              String attachmentId, String fileName, String mediaType,
                              Double width, Double height, JsonNode flow, JsonNode bpmn,
                              String changeNote, String createdBy, OffsetDateTime createdAt,
                              OffsetDateTime updatedAt, String legacyLocalId) {}

    record SourceVersionView(int version, String contentKind, String attachmentId, String fileName,
                             String mediaType, Double width, Double height, JsonNode flow, JsonNode bpmn,
                             String changeNote, String createdBy, OffsetDateTime createdAt) {}

    record LedgerRow(String assetId, String assetCode, String assetName, String topic, String orderNo,
                     int importedCount, int manualCount, int sourceCount, int replacedCount,
                     boolean hasModelDiagram, String sourceStatus) {}

    record Activity(String id, String code, String name, JsonNode attributes) {}

    record DocRow(String id, String assetId, String title, String origin, String status,
                  String replacesImportId, int currentVersion, String createdBy,
                  OffsetDateTime createdAt, OffsetDateTime updatedAt, String legacyLocalId) {}

    record VersionRow(String id, int versionNo, String contentKind, String attachmentId, String fileName,
                      String mediaType, Double width, Double height, JsonNode flow, JsonNode bpmn,
                      String changeNote, String createdBy, OffsetDateTime createdAt) {}

    record Content(String origin, String contentKind, String attachmentId, String fileName, String mediaType,
                   Double width, Double height, JsonNode flow, String bpmnJson, String changeNote) {}

    @Transactional
    SourceDocumentView create(CurrentUser actor, String assetId, SaveRequest request) {
        requireEditor(actor);
        if (request == null) throw error(HttpStatus.BAD_REQUEST, "缺少源图请求");
        String org = actor.orgId();
        String legacyLocalId = text(request.legacyLocalId(), 120, "legacyLocalId");
        if (legacyLocalId != null) {
            String existing = findLegacy(org, legacyLocalId);
            if (existing != null) return documentView(org, existing);
        }
        Activity activity = activity(org, assetId);
        String title = title(request.title(), activity);
        String replaceId = request.replacesImportId() == null || request.replacesImportId().isBlank()
                ? null : CoreData.resourceId(request.replacesImportId(), "replacesImportId");
        if (replaceId != null) {
            Boolean valid = jdbc.queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM eam_process_diagram WHERE org_id = ? AND id = ? AND asset_id = ?)
                    """, Boolean.class, org, replaceId, assetId);
            if (!Boolean.TRUE.equals(valid)) {
                throw error(HttpStatus.UNPROCESSABLE_ENTITY, "被替代的导入源图不存在或不属于当前活动");
            }
            if (activeReplacement(org, replaceId, null)) {
                throw error(HttpStatus.CONFLICT, "该导入源图已有有效的人工替代图");
            }
        }
        Content content = prepareContent(actor, request.mode(), request.kind(), request.attachmentId(),
                request.fileName(), request.width(), request.height(), request.flow(), request.changeNote());
        String id = CoreData.id();
        OffsetDateTime now = CoreData.now();
        jdbc.update("""
                INSERT INTO eam_process_source_diagram (id, org_id, asset_id, title, origin, status,
                    replaces_import_id, current_version, created_by, created_at, updated_at, legacy_local_id)
                VALUES (?, ?, ?, ?, ?, 'ACTIVE', ?, 1, ?, ?, ?, ?)
                """, id, org, assetId, title, content.origin(), replaceId, actor.id(), now, now, legacyLocalId);
        insertVersion(org, id, 1, content, actor, now);
        Map<String, Object> audit = new LinkedHashMap<>();
        audit.put("assetId", assetId);
        audit.put("diagramId", id);
        audit.put("origin", content.origin());
        audit.put("kind", content.contentKind());
        audit.put("replacesImportId", replaceId);
        data.audit(actor, "PROCESS_SOURCE_DIAGRAM_CREATED", "PROCESS_DIAGRAM", id, audit);
        return documentView(org, id);
    }

    @Transactional
    SourceDocumentView addVersion(CurrentUser actor, String id, VersionRequest request) {
        requireEditor(actor);
        if (request == null) throw error(HttpStatus.BAD_REQUEST, "缺少源图版本请求");
        String org = actor.orgId();
        DocRow doc = lockDocument(org, CoreData.resourceId(id, "sourceDiagramId"));
        if (!"ACTIVE".equals(doc.status())) throw error(HttpStatus.CONFLICT, "已退役源图不能再新增版本");
        Content content = prepareContent(actor, request.mode(), request.kind(), request.attachmentId(),
                request.fileName(), request.width(), request.height(), request.flow(), request.changeNote());
        int version = doc.currentVersion() + 1;
        OffsetDateTime now = CoreData.now();
        insertVersion(org, doc.id(), version, content, actor, now);
        jdbc.update("""
                UPDATE eam_process_source_diagram SET current_version = ?, origin = ?, updated_at = ?
                WHERE org_id = ? AND id = ?
                """, version, content.origin(), now, org, doc.id());
        data.audit(actor, "PROCESS_SOURCE_DIAGRAM_VERSION_CREATED", "PROCESS_DIAGRAM", doc.id(),
                Map.of("assetId", doc.assetId(), "version", version, "kind", content.contentKind()));
        return documentView(org, doc.id());
    }

    @Transactional
    SourceDocumentView patchTitle(CurrentUser actor, String id, TitleRequest request) {
        requireEditor(actor);
        if (request == null || request.title() == null || request.title().isBlank()) {
            throw error(HttpStatus.BAD_REQUEST, "缺少源图标题");
        }
        String org = actor.orgId();
        DocRow doc = lockDocument(org, CoreData.resourceId(id, "sourceDiagramId"));
        if (!"ACTIVE".equals(doc.status())) throw error(HttpStatus.CONFLICT, "已退役源图不能修改标题");
        String title = text(request.title(), 400, "title");
        jdbc.update("UPDATE eam_process_source_diagram SET title = ?, updated_at = ? WHERE org_id = ? AND id = ?",
                title, CoreData.now(), org, doc.id());
        data.audit(actor, "PROCESS_SOURCE_DIAGRAM_RENAMED", "PROCESS_DIAGRAM", doc.id(),
                Map.of("assetId", doc.assetId(), "before", doc.title(), "after", title));
        return documentView(org, doc.id());
    }

    @Transactional
    SourceDocumentView retire(CurrentUser actor, String id) {
        requireEditor(actor);
        String org = actor.orgId();
        DocRow doc = lockDocument(org, CoreData.resourceId(id, "sourceDiagramId"));
        if ("RETIRED".equals(doc.status())) return documentView(org, doc.id());
        jdbc.update("UPDATE eam_process_source_diagram SET status = 'RETIRED', updated_at = ? WHERE org_id = ? AND id = ?",
                CoreData.now(), org, doc.id());
        data.audit(actor, "PROCESS_SOURCE_DIAGRAM_RETIRED", "PROCESS_DIAGRAM", doc.id(),
                Map.of("assetId", doc.assetId(), "replacesImportId", doc.replacesImportId() == null ? "" : doc.replacesImportId()));
        return documentView(org, doc.id());
    }

    List<SourceVersionView> versions(CurrentUser actor, String id) {
        String org = actor.orgId();
        DocRow doc = document(org, CoreData.resourceId(id, "sourceDiagramId"));
        return jdbc.query("""
                SELECT id, version_no, content_kind, attachment_id, file_name, media_type, width, height,
                    flow_json, bpmn_json, change_note, created_by, created_at
                FROM eam_process_source_diagram_version
                WHERE org_id = ? AND diagram_id = ? ORDER BY version_no DESC
                """, (rs, row) -> versionView(versionRow(rs)), org, doc.id());
    }

    /** 当前版本为图片时返回附件 ID；读取权限由业务流程接口统一按机构判断。 */
    String imageAttachmentId(CurrentUser actor, String id) {
        List<String> ids = jdbc.query("""
                SELECT v.attachment_id FROM eam_process_source_diagram d
                JOIN eam_process_source_diagram_version v ON v.org_id = d.org_id AND v.diagram_id = d.id
                    AND v.version_no = d.current_version
                WHERE d.org_id = ? AND d.id = ? AND d.status = 'ACTIVE' AND v.content_kind = 'IMAGE'
                """, (rs, row) -> rs.getString(1), actor.orgId(), CoreData.resourceId(id, "sourceDiagramId"));
        if (ids.isEmpty() || ids.get(0) == null || ids.get(0).isBlank()) {
            throw error(HttpStatus.NOT_FOUND, "Source diagram image not found");
        }
        return ids.get(0);
    }

    List<Map<String, Object>> merged(CurrentUser actor, String assetId) {
        String org = actor.orgId();
        List<SourceDocumentView> manual = jdbc.query("""
                SELECT d.id FROM eam_process_source_diagram d
                WHERE d.org_id = ? AND d.asset_id = ? AND d.status = 'ACTIVE'
                ORDER BY d.origin, d.title, d.id
                """, (rs, row) -> documentView(org, rs.getString(1)), org, assetId);
        Map<String, String> replacedBy = new HashMap<>();
        for (SourceDocumentView doc : manual) {
            if (doc.replacesImportId() != null) replacedBy.put(doc.replacesImportId(), doc.id());
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (SourceDocumentView doc : manual) {
            Map<String, Object> item = documentMap(doc);
            item.put("sourceFileName", doc.fileName() == null ? doc.title() : doc.fileName());
            item.put("pageKind", doc.origin());
            item.put("topic", null);
            result.add(item);
        }
        for (Map<String, Object> imported : diagrams.diagrams(actor, assetId)) {
            String id = String.valueOf(imported.get("id"));
            imported.put("origin", "IMPORTED");
            imported.put("managed", false);
            imported.put("version", 0);
            imported.put("effective", !replacedBy.containsKey(id));
            imported.put("replacedById", replacedBy.get(id));
            imported.put("contentKind", "FLOW");
            imported.put("attachmentId", null);
            imported.put("fileName", imported.get("sourceFileName"));
            result.add(imported);
        }
        return result;
    }

    Map<String, Integer> sourceCountsByAsset(String org) {
        Map<String, Integer> counts = new HashMap<>(importedEffectiveCounts(org));
        for (var entry : manualCountsByAsset(org).entrySet()) {
            counts.merge(entry.getKey(), entry.getValue(), Integer::sum);
        }
        return counts;
    }

    List<LedgerRow> ledger(CurrentUser actor, String keyword, String status) {
        String org = actor.orgId();
        String baseline = data.baseline(org, false);
        if (baseline == null) return List.of();
        String requested = status == null ? "" : status.strip().toUpperCase(Locale.ROOT);
        if (!Set.of("", "MISSING", "COVERED", "MANUAL", "MODEL", "REPLACED").contains(requested)) {
            throw error(HttpStatus.BAD_REQUEST, "status 仅支持 MISSING、COVERED、MANUAL、MODEL、REPLACED");
        }
        String needle = keyword == null ? "" : keyword.strip().toLowerCase(Locale.ROOT);
        Map<String, Integer> imported = importedEffectiveCounts(org);
        Map<String, Integer> manual = manualCountsByAsset(org);
        Map<String, Integer> replaced = replacedCountsByAsset(org);
        List<LedgerRow> rows = new ArrayList<>();
        for (Asset asset : data.assetsOfTypes(org, baseline, List.of("PROCESS"), "")) {
            JsonNode attrs = asset.attributes();
            if (attrs == null) continue;
            String level = attrs.path("level").asText("");
            String processKind = attrs.path("processKind").asText("");
            String topic = attrs.path("topic").asText(attrs.path("domainName").asText(""));
            String orderNo = attrs.path("orderNo").asText("");
            if (!"L3".equals(level) && !"ACTIVITY".equals(processKind)) continue;
            if (!ProcessScenarioService.cleanProcess(asset.name(), topic, level, processKind, orderNo,
                    attrs.path("valueStreamCode").asText(""), attrs.path("valueStreamName").asText(""))) continue;
            if (!needle.isEmpty() && !(asset.name() + " " + asset.code() + " " + topic).toLowerCase(Locale.ROOT).contains(needle)) continue;
            int importedCount = imported.getOrDefault(asset.id(), 0);
            int manualCount = manual.getOrDefault(asset.id(), 0);
            int sourceCount = importedCount + manualCount;
            int replacedCount = replaced.getOrDefault(asset.id(), 0);
            boolean model = hasModelDiagram(attrs);
            boolean match = switch (requested) {
                case "", "COVERED" -> requested.isEmpty() || sourceCount > 0;
                case "MISSING" -> sourceCount == 0;
                case "MANUAL" -> manualCount > 0;
                case "MODEL" -> model;
                case "REPLACED" -> replacedCount > 0;
                default -> false;
            };
            if (!match) continue;
            String sourceStatus = sourceCount == 0 ? "MISSING" : manualCount > 0 ? "MANUAL" : "COVERED";
            rows.add(new LedgerRow(asset.id(), asset.code(), asset.name(), topic, orderNo, importedCount,
                    manualCount, sourceCount, replacedCount, model, sourceStatus));
        }
        rows.sort(Comparator.comparing(LedgerRow::topic).thenComparing(LedgerRow::orderNo)
                .thenComparing(LedgerRow::assetCode).thenComparing(LedgerRow::assetId));
        return rows;
    }

    @Transactional
    Modeling.Draft saveFlowDraft(CurrentUser actor, String draftId, FlowDraftRequest request) {
        if (!Set.of("ADMIN", "DESIGNER").contains(actor.role())) {
            throw error(HttpStatus.FORBIDDEN, "当前角色不能修改模型图");
        }
        if (request == null || request.revision() == null) throw error(HttpStatus.BAD_REQUEST, "缺少草稿修订号");
        Modeling.DraftRow draft = modeling.ownedDraft(actor, CoreData.resourceId(draftId, "draftId"));
        Modeling.checkRevision(draft, request.revision());
        if (!"DRAFT".equals(draft.status())) throw error(HttpStatus.CONFLICT, "只有草稿状态可以修改模型图");
        if (!"PROCESS".equals(draft.type())) throw error(HttpStatus.UNPROCESSABLE_ENTITY, "模型图只能写入流程资产");
        JsonNode attrs = draft.attributes();
        if (!"L3".equals(attrs.path("level").asText()) && !"ACTIVITY".equals(attrs.path("processKind").asText())) {
            throw error(HttpStatus.UNPROCESSABLE_ENTITY, "只有 L3 活动可以维护模型泳道图");
        }
        ObjectNode next = attrs.isObject() ? ((ObjectNode) attrs).deepCopy() : data.json.createObjectNode();
        JsonNode flow = request.flow();
        if (flow == null || flow.isNull()) next.remove("flow");
        else if (!flow.isObject()) throw error(HttpStatus.BAD_REQUEST, "flow 必须为对象或 null");
        else next.set("flow", flow.deepCopy());
        Modeling.Draft updated = modeling.edit(actor, draft.id(),
                new Modeling.EditDraft(draft.revision(), null, next, null, false));
        data.audit(actor, "PROCESS_MODEL_FLOW_SAVED", "DRAFT", draft.id(),
                Map.of("assetId", draft.assetId(), "hasFlow", next.hasNonNull("flow")));
        return updated;
    }

    private Content prepareContent(CurrentUser actor, String requestedMode, String requestedKind,
                                  String attachmentId, String requestedFileName, Double requestedWidth,
                                  Double requestedHeight, JsonNode flow, String requestedNote) {
        String kind = requestedKind == null ? "" : requestedKind.strip().toUpperCase(Locale.ROOT);
        if (!Set.of("IMAGE", "FLOW").contains(kind)) throw error(HttpStatus.UNPROCESSABLE_ENTITY, "kind 仅支持 image 或 flow");
        String mode = requestedMode == null ? "" : requestedMode.strip().toUpperCase(Locale.ROOT);
        if (mode.isBlank()) mode = "IMAGE".equals(kind) ? "UPLOAD" : "DRAW";
        if (!Set.of("UPLOAD", "DRAW").contains(mode)) throw error(HttpStatus.UNPROCESSABLE_ENTITY, "mode 仅支持 upload 或 draw");
        String note = text(requestedNote, 1000, "changeNote");
        if ("IMAGE".equals(kind)) {
            if ("DRAW".equals(mode)) throw error(HttpStatus.UNPROCESSABLE_ENTITY, "图片源图只能上传，不能直接绘制");
            if (attachmentId == null || attachmentId.isBlank()) throw error(HttpStatus.UNPROCESSABLE_ENTITY, "图片源图缺少附件");
            String id = CoreData.resourceId(attachmentId, "attachmentId");
            List<Map<String, Object>> rows = jdbc.queryForList("""
                    SELECT file_name, media_type FROM eam_attachment
                    WHERE org_id = ? AND id = ? AND (owner_id = ? OR ? = TRUE)
                    """, actor.orgId(), id, actor.id(), "ADMIN".equals(actor.role()));
            if (rows.isEmpty()) throw error(HttpStatus.NOT_FOUND, "源图附件不存在");
            String mediaType = String.valueOf(rows.get(0).get("media_type"));
            if (!Set.of("image/png", "image/jpeg").contains(mediaType)) {
                throw error(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "源图附件仅支持 PNG、JPG、JPEG");
            }
            return new Content("UPLOAD", "IMAGE", id, String.valueOf(rows.get(0).get("file_name")), mediaType,
                    positive(requestedWidth), positive(requestedHeight), null, null, note);
        }
        validateFlow(flow);
        @SuppressWarnings("unchecked")
        Map<String, Object> flowMap = data.json.convertValue(flow, Map.class);
        Map<String, Object> bpmn = diagrams.toBpmn(flowMap);
        Double width = positive(requestedWidth) != null ? positive(requestedWidth) : positive(flow.path("width").asDouble(0));
        Double height = positive(requestedHeight) != null ? positive(requestedHeight) : positive(flow.path("height").asDouble(0));
        String fileName = requestedFileName == null || requestedFileName.isBlank()
                ? ("DRAW".equals(mode) ? "直接绘制" : "上传源泳道图.json") : text(requestedFileName, 400, "fileName");
        return new Content(mode, "FLOW", null, fileName, "application/json", width, height,
                flow.deepCopy(), data.encode(bpmn), note);
    }

    private void validateFlow(JsonNode flow) {
        if (flow == null || !flow.isObject() || !flow.path("lanes").isArray() || !flow.path("nodes").isArray()
                || !flow.path("edges").isArray()) {
            throw error(HttpStatus.UNPROCESSABLE_ENTITY, "源泳道图需要包含 lanes / nodes / edges");
        }
        if (flow.path("lanes").isEmpty()) throw error(HttpStatus.UNPROCESSABLE_ENTITY, "源泳道图至少需要 1 条泳道");
        if (flow.path("nodes").size() < 2) throw error(HttpStatus.UNPROCESSABLE_ENTITY, "源泳道图至少需要 2 个步骤节点");
        if (flow.path("edges").isEmpty()) throw error(HttpStatus.UNPROCESSABLE_ENTITY, "源泳道图至少需要 1 条连线");
        Set<String> nodeIds = ids(flow.path("nodes"), "步骤节点");
        Set<String> laneIds = ids(flow.path("lanes"), "泳道");
        if (laneIds.isEmpty()) throw error(HttpStatus.UNPROCESSABLE_ENTITY, "源泳道图至少需要 1 条泳道");
        Set<String> edgeIds = new HashSet<>();
        for (JsonNode node : flow.path("nodes")) {
            if (node.path("name").asText("").isBlank()) throw error(HttpStatus.UNPROCESSABLE_ENTITY, "步骤名称不能为空");
        }
        for (JsonNode lane : flow.path("lanes")) {
            if (lane.path("name").asText("").isBlank()) throw error(HttpStatus.UNPROCESSABLE_ENTITY, "泳道名称不能为空");
        }
        for (JsonNode edge : flow.path("edges")) {
            String id = edge.path("id").asText("");
            if (id.isBlank() || !edgeIds.add(id)) throw error(HttpStatus.UNPROCESSABLE_ENTITY, "连线 ID 缺失或重复");
            if (!nodeIds.contains(edge.path("from").asText()) || !nodeIds.contains(edge.path("to").asText())) {
                throw error(HttpStatus.UNPROCESSABLE_ENTITY, "连线引用了不存在的步骤节点");
            }
        }
    }

    private static Set<String> ids(JsonNode array, String label) {
        Set<String> ids = new HashSet<>();
        for (JsonNode item : array) {
            String id = item.path("id").asText("");
            if (id.isBlank() || !ids.add(id)) throw error(HttpStatus.UNPROCESSABLE_ENTITY, label + " ID 缺失或重复");
        }
        return ids;
    }

    private Activity activity(String org, String assetId) {
        String baseline = data.baseline(org, false);
        if (baseline == null) throw error(HttpStatus.CONFLICT, "当前机构没有发布基线");
        List<Activity> rows = jdbc.query("""
                SELECT a.id, a.code, v.asset_name, v.attributes_json
                FROM eam_baseline_member m
                JOIN eam_asset a ON a.org_id = m.org_id AND a.id = m.asset_id
                JOIN eam_asset_version v ON v.org_id = m.org_id AND v.asset_id = m.asset_id
                    AND v.version_number = m.version_number
                WHERE m.org_id = ? AND m.baseline_id = ? AND m.asset_id = ? AND a.asset_type = 'PROCESS'
                """, (rs, row) -> new Activity(rs.getString(1), rs.getString(2), rs.getString(3),
                data.node(rs.getString(4))), org, baseline, assetId);
        if (rows.isEmpty()) throw error(HttpStatus.UNPROCESSABLE_ENTITY, "源图只能挂到当前基线的流程活动");
        Activity activity = rows.get(0);
        JsonNode attrs = activity.attributes();
        if (!"L3".equals(attrs.path("level").asText()) && !"ACTIVITY".equals(attrs.path("processKind").asText())) {
            throw error(HttpStatus.UNPROCESSABLE_ENTITY, "人工源图只能挂到 L3 活动");
        }
        return activity;
    }

    private String findLegacy(String org, String legacyLocalId) {
        List<String> rows = jdbc.query("SELECT id FROM eam_process_source_diagram WHERE org_id = ? AND legacy_local_id = ?",
                (rs, row) -> rs.getString(1), org, legacyLocalId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private boolean activeReplacement(String org, String importId, String excludeDocId) {
        if (excludeDocId == null) {
            return Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM eam_process_source_diagram
                        WHERE org_id = ? AND status = 'ACTIVE' AND replaces_import_id = ?)
                    """, Boolean.class, org, importId));
        }
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM eam_process_source_diagram
                    WHERE org_id = ? AND status = 'ACTIVE' AND replaces_import_id = ? AND id <> ?)
                """, Boolean.class, org, importId, excludeDocId));
    }

    private void insertVersion(String org, String diagramId, int version, Content content,
                               CurrentUser actor, OffsetDateTime now) {
        jdbc.update("""
                INSERT INTO eam_process_source_diagram_version (id, org_id, diagram_id, version_no, content_kind,
                    attachment_id, file_name, media_type, width, height, flow_json, bpmn_json, created_by, created_at, change_note)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, CoreData.id(), org, diagramId, version, content.contentKind(), content.attachmentId(),
                content.fileName(), content.mediaType(), content.width(), content.height(),
                content.flow() == null ? null : data.encode(content.flow()), content.bpmnJson(),
                actor.id(), now, content.changeNote());
    }

    private String title(String raw, Activity activity) {
        if (raw == null || raw.isBlank()) return activity.name() + " · 源泳道图";
        return text(raw, 400, "title");
    }

    private DocRow lockDocument(String org, String id) {
        return one(jdbc.query("""
                SELECT id, asset_id, title, origin, status, replaces_import_id, current_version, created_by,
                    created_at, updated_at, legacy_local_id
                FROM eam_process_source_diagram WHERE org_id = ? AND id = ? FOR UPDATE
                """, (rs, row) -> docRow(rs), org, id), "Source diagram");
    }

    private DocRow document(String org, String id) {
        return one(jdbc.query("""
                SELECT id, asset_id, title, origin, status, replaces_import_id, current_version, created_by,
                    created_at, updated_at, legacy_local_id
                FROM eam_process_source_diagram WHERE org_id = ? AND id = ?
                """, (rs, row) -> docRow(rs), org, id), "Source diagram");
    }

    private static DocRow docRow(ResultSet rs) throws SQLException {
        return new DocRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getInt(7), rs.getString(8), rs.getObject(9, OffsetDateTime.class),
                rs.getObject(10, OffsetDateTime.class), rs.getString(11));
    }

    private VersionRow version(String org, String diagramId, int versionNo) {
        return one(jdbc.query("""
                SELECT id, version_no, content_kind, attachment_id, file_name, media_type, width, height,
                    flow_json, bpmn_json, change_note, created_by, created_at
                FROM eam_process_source_diagram_version
                WHERE org_id = ? AND diagram_id = ? AND version_no = ?
                """, (rs, row) -> versionRow(rs), org, diagramId, versionNo), "Source diagram version");
    }

    private VersionRow versionRow(ResultSet rs) throws SQLException {
        return new VersionRow(rs.getString(1), rs.getInt(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), (Double) rs.getObject(7), (Double) rs.getObject(8),
                rs.getString(9) == null ? null : data.node(rs.getString(9)),
                rs.getString(10) == null ? null : data.node(rs.getString(10)),
                rs.getString(11), rs.getString(12), rs.getObject(13, OffsetDateTime.class));
    }

    private SourceVersionView versionView(VersionRow row) {
        return new SourceVersionView(row.versionNo(), row.contentKind(), row.attachmentId(), row.fileName(),
                row.mediaType(), row.width(), row.height(), row.flow(), row.bpmn(), row.changeNote(),
                row.createdBy(), row.createdAt());
    }

    private SourceDocumentView documentView(String org, String id) {
        DocRow doc = document(org, id);
        VersionRow version = version(org, id, doc.currentVersion());
        return new SourceDocumentView(doc.id(), doc.assetId(), doc.title(), doc.origin(), doc.status(),
                true, doc.currentVersion(), "ACTIVE".equals(doc.status()), doc.replacesImportId(),
                null, version.contentKind(), version.attachmentId(), version.fileName(), version.mediaType(),
                version.width(), version.height(), version.flow(), version.bpmn(), version.changeNote(),
                version.createdBy(), version.createdAt(), doc.updatedAt(), doc.legacyLocalId());
    }

    private Map<String, Object> documentMap(SourceDocumentView doc) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", doc.id());
        item.put("assetId", doc.assetId());
        item.put("title", doc.title());
        item.put("origin", doc.origin());
        item.put("status", doc.status());
        item.put("managed", true);
        item.put("version", doc.version());
        item.put("effective", doc.effective());
        item.put("replacesImportId", doc.replacesImportId());
        item.put("replacedById", doc.replacedById());
        item.put("contentKind", doc.contentKind());
        item.put("attachmentId", doc.attachmentId());
        item.put("fileName", doc.fileName());
        item.put("mediaType", doc.mediaType());
        item.put("width", doc.width());
        item.put("height", doc.height());
        item.put("flow", doc.flow());
        item.put("bpmn", doc.bpmn());
        item.put("changeNote", doc.changeNote());
        item.put("createdBy", doc.createdBy());
        item.put("createdAt", doc.createdAt());
        item.put("updatedAt", doc.updatedAt());
        item.put("legacyLocalId", doc.legacyLocalId());
        return item;
    }

    private Map<String, Integer> importedEffectiveCounts(String org) {
        Map<String, Integer> counts = new HashMap<>();
        jdbc.query("""
                SELECT d.asset_id, COUNT(*) FROM eam_process_diagram d
                WHERE d.org_id = ? AND d.asset_id IS NOT NULL
                    AND NOT EXISTS (
                        SELECT 1 FROM eam_process_source_diagram s
                        WHERE s.org_id = d.org_id AND s.status = 'ACTIVE' AND s.replaces_import_id = d.id
                    )
                GROUP BY d.asset_id
                """, rs -> { counts.put(rs.getString(1), rs.getInt(2)); }, org);
        return counts;
    }

    private Map<String, Integer> manualCountsByAsset(String org) {
        Map<String, Integer> counts = new HashMap<>();
        jdbc.query("""
                SELECT asset_id, COUNT(*) FROM eam_process_source_diagram
                WHERE org_id = ? AND status = 'ACTIVE' GROUP BY asset_id
                """, rs -> { counts.put(rs.getString(1), rs.getInt(2)); }, org);
        return counts;
    }

    private Map<String, Integer> replacedCountsByAsset(String org) {
        Map<String, Integer> counts = new HashMap<>();
        jdbc.query("""
                SELECT asset_id, COUNT(*) FROM eam_process_source_diagram
                WHERE org_id = ? AND status = 'ACTIVE' AND replaces_import_id IS NOT NULL GROUP BY asset_id
                """, rs -> { counts.put(rs.getString(1), rs.getInt(2)); }, org);
        return counts;
    }

    private static boolean hasModelDiagram(JsonNode attrs) {
        JsonNode flow = attrs == null ? null : attrs.get("flow");
        return flow != null && flow.isObject() && flow.path("nodes").isArray() && !flow.path("nodes").isEmpty()
                && flow.path("edges").isArray() && !flow.path("edges").isEmpty();
    }

    private static Double positive(Double value) {
        return value != null && Double.isFinite(value) && value > 0 ? value : null;
    }

    private static String text(String value, int max, String field) {
        if (value == null || value.isBlank()) return null;
        String result = value.strip();
        if (result.length() > max) throw error(HttpStatus.BAD_REQUEST, field + " 不得超过 " + max + " 个字符");
        return result;
    }

    private static void requireEditor(CurrentUser actor) {
        if (!Set.of("ADMIN", "DESIGNER").contains(actor.role())) {
            throw error(HttpStatus.FORBIDDEN, "当前角色不能维护源泳道图");
        }
    }

    private static <T> T one(List<T> rows, String label) {
        if (rows.isEmpty()) throw error(HttpStatus.NOT_FOUND, label + " not found");
        return rows.get(0);
    }
}
