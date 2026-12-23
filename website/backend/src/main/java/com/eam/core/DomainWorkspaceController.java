package com.eam.core;

import static com.eam.core.CoreData.resourceId;

import com.eam.security.Access;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 业务领域模型读取接口。
 *
 * 业务领域是业务架构的顶层模型资产，不是流程专题。这里只返回真实的领域资产，
 * 并屏蔽源表模板说明行被误识别为 DOMAIN 的占位名称。
 */
@RestController
@RequestMapping("/api/v1/modeling/domains")
class DomainWorkspaceController {
    private final CoreData data;

    DomainWorkspaceController(CoreData data) {
        this.data = data;
    }

    private record DomainRow(String id, String code, String name, int version, String domainLevelName,
                             String serviceClass, String purpose, String definition, String scope,
                             String scopeInclude, String scopeExclude, String capabilityText,
                             String executiveRole, String systems, String departments,
                             String standardCode, String sourceCode) {}

    private record DomainWorkspace(String baselineId, List<DomainRow> domains) {}

    private static boolean validSourceDomain(String name) {
        if (name == null) return false;
        String value = name.strip();
        return !value.isEmpty()
                && !value.startsWith("当前已确认的业务领域名称")
                && !value.startsWith("依据：")
                && !value.startsWith("业务领域编码M19沿用");
    }

    @GetMapping("/workspace")
    DomainWorkspace workspace(@RequestParam(required = false) String baselineId) {
        String org = Access.user().orgId();
        String baseline = baselineId == null || baselineId.isBlank()
                ? data.baseline(org, false)
                : resourceId(baselineId, "baselineId");
        if (baseline == null) return new DomainWorkspace(null, List.of());
        List<DomainRow> domains = data.assetsOfTypes(org, baseline, List.of("DOMAIN"), "").stream()
                .filter(asset -> validSourceDomain(asset.name()))
                .map(asset -> {
                    JsonNode attrs = asset.attributes();
                    return new DomainRow(asset.id(), asset.code(), asset.name(), asset.version(),
                            text(attrs, "domainLevelName"), text(attrs, "serviceClass"), text(attrs, "purpose"),
                            text(attrs, "definition"), text(attrs, "scope"), text(attrs, "scopeInclude"),
                            text(attrs, "scopeExclude"), text(attrs, "capabilityText"), text(attrs, "executiveRole"),
                            text(attrs, "systems"), text(attrs, "departments"), text(attrs, "standardCode"),
                            text(attrs, "sourceCode"));
                })
                .toList();
        return new DomainWorkspace(baseline, domains);
    }

    private static String text(JsonNode node, String key) {
        if (node == null) return "";
        JsonNode value = node.get(key);
        return value == null || value.isNull() ? "" : value.asText("").strip();
    }
}
