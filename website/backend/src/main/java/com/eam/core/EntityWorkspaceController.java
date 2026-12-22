package com.eam.core;

import static com.eam.core.CoreData.resourceId;

import com.eam.security.Access;
import java.util.ArrayList;
import java.util.List;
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

    private record EntityRelation(String id, String sourceId, String targetId, String type,
                                  String key, String name, String rawType) {}

    private record EntityWorkspace(String baselineId, List<CoreData.Asset> entities, List<ObjectRef> objects) {}

    private record CrudWorkspace(String baselineId, List<CoreData.Asset> nodes, List<CoreData.Edge> edges) {}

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
        List<CoreData.Asset> entities = data.assetsOfTypes(org, baseline, List.of("ENTITY"), "entity");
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
        return new CrudWorkspace(baseline, nodes, edges);
    }
}
