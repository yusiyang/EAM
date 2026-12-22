package com.eam.core;

import static com.eam.core.CoreData.resourceId;

import com.eam.security.Access;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 实体模型专用读取接口。
 *
 * 实体模型有 2300+ 实体和数千个任务，旧的 businessView=entity / 全量 graph 查询
 * 会把无关的业务资产和流程画布一并序列化。这里按页签只返回各自需要的列与属性，
 * 并把读取范围下推到 asset_type / relation_type，避免反复装载整个业务域。
 */
@RestController
@RequestMapping("/api/v1/modeling/entities")
class EntityWorkspaceController {
    private final CoreData data;

    EntityWorkspaceController(CoreData data) {
        this.data = data;
    }

    private record ObjectRef(String id, String code, String name, String subject) {}

    private record EntitySummary(String id, String code, String name, int version, String object, boolean core,
                                 String purpose, String description, String mode, String action, String source) {}

    private record EntityRelation(String id, String sourceId, String targetId, String type,
                                  String key, String name, String rawType) {}

    private record EntityWorkspace(String baselineId, List<EntitySummary> entities, List<ObjectRef> objects) {}

    private record CrudEntity(String id, String code, String name, String object, boolean core) {}

    private record CrudTask(String id, String key, String code, String name, String orderNo, String activity,
                            String domain, String role, String mode, JsonNode crud) {}

    private record CrudWorkspace(String baselineId, List<CrudEntity> entities, List<CrudTask> tasks) {}

    private String baseline(String org, String baselineId) {
        return baselineId == null || baselineId.isBlank()
                ? data.baseline(org, false)
                : resourceId(baselineId, "baselineId");
    }

    @GetMapping("/workspace")
    EntityWorkspace workspace(@RequestParam(required = false) String baselineId) {
        String org = Access.user().orgId();
        String baseline = baseline(org, baselineId);
        if (baseline == null) return new EntityWorkspace(null, List.of(), List.of());
        List<EntitySummary> entities = data.assetsOfTypes(org, baseline, List.of("ENTITY"), "entitySummary").stream()
                .map(asset -> {
                    JsonNode attrs = asset.attributes();
                    return new EntitySummary(asset.id(), asset.code(), asset.name(), asset.version(),
                            text(attrs, "businessObject"), attrs.path("isCore").asBoolean(false),
                            text(attrs, "purpose"), text(attrs, "description"), text(attrs, "implementationMode"),
                            text(attrs, "sourceAction"), text(attrs, "source"));
                })
                .toList();
        List<ObjectRef> objects = data.assetsOfTypes(org, baseline, List.of("BUSINESS_OBJECT"), "objectSummary").stream()
                .map(asset -> new ObjectRef(asset.id(), asset.code(), asset.name(),
                        asset.attributes() == null ? "" : asset.attributes().path("subject").asText("")))
                .toList();
        return new EntityWorkspace(baseline, entities, objects);
    }

    @GetMapping("/relations")
    List<EntityRelation> relations(@RequestParam(required = false) String baselineId) {
        String org = Access.user().orgId();
        String baseline = baseline(org, baselineId);
        if (baseline == null) return List.of();
        return data.jdbc.query("""
                SELECT r.id, r.source_id, r.target_id, r.relation_type, r.relation_key, r.relation_name, r.raw_type
                FROM eam_relation_version r
                JOIN eam_baseline_member sm ON sm.org_id = r.org_id AND sm.baseline_id = ?
                    AND sm.asset_id = r.source_id AND sm.version_number = r.source_version
                JOIN eam_baseline_member tm ON tm.org_id = r.org_id AND tm.baseline_id = ?
                    AND tm.asset_id = r.target_id
                JOIN eam_asset sa ON sa.org_id = r.org_id AND sa.id = r.source_id
                JOIN eam_asset ta ON ta.org_id = r.org_id AND ta.id = r.target_id
                WHERE r.org_id = ? AND r.relation_type IN ('RELATES_TO', 'DEPENDS_ON')
                    AND sa.asset_type = 'ENTITY' AND ta.asset_type = 'ENTITY'
                ORDER BY r.source_id, r.target_id, r.id
                """, (rs, row) -> new EntityRelation(
                rs.getString("id"), rs.getString("source_id"), rs.getString("target_id"),
                rs.getString("relation_type"), rs.getString("relation_key"),
                rs.getString("relation_name"), rs.getString("raw_type")),
                baseline, baseline, org);
    }

    @GetMapping("/crud-workspace")
    CrudWorkspace crudWorkspace(@RequestParam(required = false) String baselineId) {
        String org = Access.user().orgId();
        String baseline = baseline(org, baselineId);
        if (baseline == null) return new CrudWorkspace(null, List.of(), List.of());
        Set<String> types = Set.of("ENTITY", "PROCESS", "DOMAIN");
        List<CoreData.Asset> nodes = new ArrayList<>(data.assetsOfTypes(org, baseline, types, "crud"));
        List<CoreData.Edge> edges = data.jdbc.query("""
                SELECT r.id, r.source_id, r.target_id, r.relation_type
                FROM eam_relation_version r
                JOIN eam_baseline_member sm ON sm.org_id = r.org_id AND sm.baseline_id = ?
                    AND sm.asset_id = r.source_id AND sm.version_number = r.source_version
                JOIN eam_baseline_member tm ON tm.org_id = r.org_id AND tm.baseline_id = ?
                    AND tm.asset_id = r.target_id
                JOIN eam_asset sa ON sa.org_id = r.org_id AND sa.id = r.source_id
                JOIN eam_asset ta ON ta.org_id = r.org_id AND ta.id = r.target_id
                WHERE r.org_id = ? AND r.relation_type IN ('PART_OF', 'TREE_PARENT')
                    AND sa.asset_type IN ('PROCESS', 'DOMAIN') AND ta.asset_type IN ('PROCESS', 'DOMAIN')
                ORDER BY r.source_id, r.target_id, r.id
                """, (rs, row) -> new CoreData.Edge(
                rs.getString("id"), rs.getString("source_id"), rs.getString("target_id"),
                rs.getString("relation_type")), baseline, baseline, org);
        Map<String, CoreData.Asset> byId = new HashMap<>();
        Map<String, CoreData.Asset> byCode = new HashMap<>();
        for (CoreData.Asset node : nodes) {
            byId.put(node.id(), node);
            if (!"ENTITY".equals(node.type())) byCode.put(node.code().strip().toUpperCase(Locale.ROOT), node);
        }
        Map<String, CoreData.Asset> parent = new HashMap<>();
        for (CoreData.Asset node : nodes) {
            if (!"PROCESS".equals(node.type()) && !"DOMAIN".equals(node.type())) continue;
            String code = text(node.attributes(), "parentCode").strip().toUpperCase(Locale.ROOT);
            CoreData.Asset target = code.isEmpty() ? null : byCode.get(code);
            if (target != null && target != node) parent.put(node.id(), target);
        }
        for (CoreData.Edge edge : edges) {
            CoreData.Asset source = byId.get(edge.sourceId());
            CoreData.Asset target = byId.get(edge.targetId());
            if (source == null || target == null || source == target) continue;
            boolean sameProcess = "PART_OF".equals(edge.type()) && "PROCESS".equals(source.type())
                    && "PROCESS".equals(target.type()) && levelRank(source).compareTo(levelRank(target)) > 0;
            if ("TREE_PARENT".equals(edge.type()) || sameProcess) {
                parent.put(source.id(), target);
            } else if ("PART_OF".equals(edge.type()) && "PROCESS".equals(source.type())
                    && "DOMAIN".equals(target.type()) && !parent.containsKey(source.id())) {
                parent.put(source.id(), target);
            }
        }
        Map<String, CoreData.Asset> domains = new HashMap<>();
        for (CoreData.Asset node : nodes) {
            if (!"DOMAIN".equals(node.type())) continue;
            domains.put(node.code().strip().toUpperCase(Locale.ROOT), node);
            domains.put(node.name().strip(), node);
        }
        for (CoreData.Asset node : nodes) {
            if (!"PROCESS".equals(node.type()) || parent.containsKey(node.id())) continue;
            for (String key : List.of("domainCode", "domainName", "businessDomain")) {
                String value = text(node.attributes(), key);
                if (value.isBlank()) continue;
                CoreData.Asset domain = domains.get(value.toUpperCase(Locale.ROOT));
                if (domain == null) domain = domains.get(value);
                if (domain != null) { parent.put(node.id(), domain); break; }
            }
        }
        List<CrudEntity> entities = new ArrayList<>();
        List<CrudTask> tasks = new ArrayList<>();
        for (CoreData.Asset node : nodes) {
            JsonNode attrs = node.attributes() == null ? data.json.createObjectNode() : node.attributes();
            if ("ENTITY".equals(node.type())) {
                entities.add(new CrudEntity(node.id(), node.code(), node.name(),
                        text(attrs, "businessObject"), attrs.path("isCore").asBoolean(false)));
                continue;
            }
            if (!"PROCESS".equals(node.type())) continue;
            String level = text(attrs, "level");
            String processKind = text(attrs, "processKind");
            if (!"L4".equals(level) && !"TASK".equals(processKind)) continue;
            CoreData.Asset p = parent.get(node.id());
            String activity = p != null && "PROCESS".equals(p.type()) ? p.name() : text(attrs, "flowName");
            if (activity.isBlank()) activity = "未归活动";
            String domain = "";
            CoreData.Asset cursor = p;
            int guard = 0;
            while (cursor != null && guard++ < 12) {
                if ("DOMAIN".equals(cursor.type())) { domain = cursor.name(); break; }
                cursor = parent.get(cursor.id());
            }
            if (domain.isBlank()) domain = text(attrs, "domainName");
            if (domain.isBlank()) domain = "未归领域";
            JsonNode crud = attrs.get("entityCrud");
            tasks.add(new CrudTask(node.id(), node.id(), node.code(), node.name(), text(attrs, "orderNo"),
                    activity, domain, text(attrs, "businessRole"), text(attrs, "operationMode"), crud));
        }
        return new CrudWorkspace(baseline, entities, tasks);
    }

    private static String text(JsonNode node, String key) {
        if (node == null) return "";
        JsonNode value = node.get(key);
        return value == null || value.isNull() ? "" : value.asText("").strip();
    }

    private static String levelRank(CoreData.Asset asset) {
        return text(asset.attributes(), "level");
    }
}
