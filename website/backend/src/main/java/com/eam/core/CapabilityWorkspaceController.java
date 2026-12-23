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
 * 能力模型专用读取接口。
 *
 * 能力模型只需要 160+ 条能力及其高阶需求文本引用；不随能力目录装载流程、实体、关系图等无关业务资产。
 */
@RestController
@RequestMapping("/api/v1/modeling/capabilities")
class CapabilityWorkspaceController {
    private final CoreData data;

    CapabilityWorkspaceController(CoreData data) {
        this.data = data;
    }

    private record CapabilityRow(String id, String code, String name, int version,
                                 String implementationStatus, String level, String domain, String topicText,
                                 String sourceBasis, String ownerDepartment, String responsibleComponentText,
                                 String responsibleActivityText, String purpose, String definition, String scope,
                                 String standardCode, String level1Name, String level2Name, int sourceOrder) {}

    private record RequirementRow(String id, String code, String name, int version, String number, String domain,
                                  String priority, String relatedCapabilities, String description, String painPoint,
                                  String expectedOutcome, String digitalDirection, String proposingDepartment) {}

    private record DomainRef(String id, String code, String name) {}

    private record CapabilityWorkspace(String baselineId, List<CapabilityRow> capabilities,
                                       List<RequirementRow> requirements, List<DomainRef> domains) {}

    private String baseline(String org, String baselineId) {
        return baselineId == null || baselineId.isBlank()
                ? data.baseline(org, false)
                : resourceId(baselineId, "baselineId");
    }

    @GetMapping("/workspace")
    CapabilityWorkspace workspace(@RequestParam(required = false) String baselineId) {
        String org = Access.user().orgId();
        String baseline = baseline(org, baselineId);
        if (baseline == null) return new CapabilityWorkspace(null, List.of(), List.of(), List.of());

        List<CapabilityRow> capabilities = data.assetsOfTypes(org, baseline, List.of("CAPABILITY"), "").stream()
                .map(asset -> {
                    JsonNode attrs = asset.attributes();
                    return new CapabilityRow(asset.id(), asset.code(), asset.name(), asset.version(),
                            text(attrs, "implementationStatus"), text(attrs, "level"), text(attrs, "domainName"),
                            text(attrs, "topicText"), text(attrs, "sourceBasis"), text(attrs, "ownerDepartment"),
                            text(attrs, "responsibleComponentText"), text(attrs, "responsibleActivityText"),
                            text(attrs, "purpose"), text(attrs, "definition"), text(attrs, "scope"),
                            text(attrs, "standardCode"), text(attrs, "level1Name"), text(attrs, "level2Name"),
                            integer(attrs, "sourceOrder"));
                })
                .toList();

        List<RequirementRow> requirements = data.assetsOfTypes(org, baseline, List.of("HIGH_REQUIREMENT"), "").stream()
                .map(asset -> {
                    JsonNode attrs = asset.attributes();
                    return new RequirementRow(asset.id(), asset.code(), asset.name(), asset.version(),
                            text(attrs, "requirementNo"), text(attrs, "domainName"), text(attrs, "priority"),
                            text(attrs, "relatedCapabilities"), text(attrs, "description"),
                            text(attrs, "painPoint"), text(attrs, "expectedOutcome"), text(attrs, "digitalDirection"),
                            text(attrs, "proposingDepartment"));
                })
                .toList();

        List<DomainRef> domains = data.assetsOfTypes(org, baseline, List.of("DOMAIN"), "objectSummary").stream()
                .map(asset -> new DomainRef(asset.id(), asset.code(), asset.name()))
                .toList();

        return new CapabilityWorkspace(baseline, capabilities, requirements, domains);
    }

    private static String text(JsonNode node, String key) {
        if (node == null) return "";
        JsonNode value = node.get(key);
        return value == null || value.isNull() ? "" : value.asText("").strip();
    }

    private static int integer(JsonNode node, String key) {
        if (node == null) return 0;
        JsonNode value = node.get(key);
        return value == null || value.isNull() ? 0 : value.asInt(0);
    }
}
