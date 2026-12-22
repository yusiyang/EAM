package com.eam.core;

import static com.eam.core.CoreData.resourceId;

import com.eam.security.Access;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 业务对象模块的轻量读取接口。
 *
 * 业务对象全景只需要「对象 → 承载实体」的归属索引；复用完整 /modeling/graph
 * 会把所有对象定义、实体包装字段与全套关系边都序列化出来。这里只返回归属关系的
 * 四个轻量字段，供前端在后台补齐实体统计与实体明细。
 */
@RestController
@RequestMapping("/api/v1/modeling/business-objects")
class BusinessObjectController {
    private final CoreData data;

    BusinessObjectController(CoreData data) {
        this.data = data;
    }

    record EntityLink(String objectId, String entityId, String entityCode, String entityName) {}

    @GetMapping("/entity-links")
    List<EntityLink> entityLinks(@RequestParam(required = false) String baselineId) {
        String org = Access.user().orgId();
        String baseline = baselineId == null || baselineId.isBlank()
                ? data.baseline(org, false)
                : resourceId(baselineId, "baselineId");
        if (baseline == null) return List.of();
        return data.jdbc.query("""
                SELECT r.target_id, r.source_id, sa.code, sv.asset_name
                FROM eam_relation_version r
                JOIN eam_baseline_member sm ON sm.org_id = r.org_id AND sm.baseline_id = ?
                    AND sm.asset_id = r.source_id AND sm.version_number = r.source_version
                JOIN eam_baseline_member tm ON tm.org_id = r.org_id AND tm.baseline_id = ?
                    AND tm.asset_id = r.target_id
                JOIN eam_asset sa ON sa.org_id = r.org_id AND sa.id = r.source_id
                JOIN eam_asset_version sv ON sv.org_id = r.org_id AND sv.asset_id = r.source_id
                    AND sv.version_number = r.source_version
                JOIN eam_asset ta ON ta.org_id = r.org_id AND ta.id = r.target_id
                WHERE r.org_id = ? AND r.relation_type = 'BELONGS_TO_OBJECT'
                    AND sa.asset_type = 'ENTITY' AND ta.asset_type = 'BUSINESS_OBJECT'
                ORDER BY r.target_id, sv.asset_name, r.source_id
                """, (rs, row) -> new EntityLink(
                rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)),
                baseline, baseline, org);
    }
}
