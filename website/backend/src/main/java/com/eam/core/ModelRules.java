package com.eam.core;

import com.eam.core.CoreData.Graph;
import com.eam.core.Modeling.DraftRow;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;

final class ModelRules {
    private static final String POLICY = "core-structure-v2";
    private final Map<String, Object> evidence = new LinkedHashMap<>();

    record Validation(String status, String policyVersion, List<String> checks, Map<String, Object> evidence) {}

    static boolean projectAllowsChange(String status) {
        return status == null || !Set.of("PAUSED", "CLOSED", "TERMINATED").contains(status);
    }

    static Validation validate(DraftRow draft, Graph baseline, String projectStatus) {
        var rules = new ModelRules();
        rules.check(!draft.name().isBlank() && !draft.type().isBlank() && !draft.code().isBlank()
                && CoreData.DOMAINS.contains(draft.domain()) && draft.attributes().isObject(),
                "REQUIRED_FIELDS", "资产名称、类型、编码、架构域与属性必须完整");
        rules.evidence.put("REQUIRED_FIELDS", draft.type());
        if (projectStatus != null) {
            rules.check(projectAllowsChange(projectStatus),
                    "PROJECT_REFERENCE", "项目状态不允许提交变更：" + projectStatus);
            rules.evidence.put("PROJECT_REFERENCE", projectStatus);
        }
        rules.hierarchy(draft, baseline);
        if (draft.domain().equals("BUSINESS")) rules.business(draft, baseline);
        var attrs = draft.attributes();
        if (attrs.has("flow")) rules.flow(attrs.get("flow"));
        if (attrs.has("er")) rules.er(attrs.get("er"));
        return rules.result("PASSED");
    }

    private Validation result(String status) {
        return new Validation(status, POLICY, List.copyOf(evidence.keySet()), evidence);
    }

    private void check(boolean valid, String rule, String message) {
        if (valid) return;
        evidence.put(rule, Map.of("error", message));
        var ex = CoreData.error(HttpStatus.UNPROCESSABLE_ENTITY, message);
        ex.getBody().setProperty("rule", rule);
        ex.getBody().setProperty("validation", result("FAILED"));
        throw ex;
    }

    private record Code(String domain, String code) {}

    private void hierarchy(DraftRow draft, Graph baseline) {
        var ids = new HashSet<String>();
        var byCode = new HashMap<Code, String>();
        for (var asset : baseline.nodes()) {
            ids.add(asset.id());
            byCode.put(new Code(asset.domain(), asset.code()), asset.id());
        }
        var id = draft.assetId();
        var code = new Code(draft.domain(), draft.code());
        check(draft.baseVersion() == null ? !byCode.containsKey(code) : id.equals(byCode.get(code)),
                "ASSET_IDENTITY", "资产编码与基线不一致");
        evidence.put("ASSET_IDENTITY", draft.code());
        byCode.put(code, id);
        var parents = new HashMap<String, Set<String>>();
        // Replace the draft's former outgoing links, retaining all other baseline links.
        for (var asset : baseline.nodes()) {
            if (asset.id().equals(id)) continue;
            String parent = byCode.get(new Code(asset.domain(), parentCode(asset.attributes())));
            if (parent != null) link(parents, asset.id(), parent);
        }
        for (var edge : baseline.edges()) {
            if (!edge.sourceId().equals(id) && "PART_OF".equalsIgnoreCase(edge.type())) {
                link(parents, edge.sourceId(), edge.targetId());
            }
        }
        for (var relation : draft.relations()) {
            check(!id.equals(relation.targetId()) && ids.contains(relation.targetId()),
                    "TENANT_RELATION_TARGETS", "资产关系不能自引用，目标必须属于当前基线");
            if ("PART_OF".equalsIgnoreCase(relation.type())) link(parents, id, relation.targetId());
        }
        evidence.put("TENANT_RELATION_TARGETS", draft.relations().size());
        var value = draft.attributes().path("parentCode");
        check(value.isMissingNode() || value.isNull() || value.isTextual(), "PARENT_REFERENCE", "上级编码必须为文本");
        String parent = parentCode(draft.attributes());
        if (!parent.isEmpty()) {
            String target = byCode.get(new Code(draft.domain(), parent));
            check(target != null, "PARENT_REFERENCE", "当前架构域中不存在上级编码：" + parent);
            link(parents, id, target);
        }
        var ancestors = reachable(parents, parents.getOrDefault(id, Set.of()));
        check(!ancestors.contains(id), "HIERARCHY_CYCLE", "上级编码或 PART_OF 关系导致自引用或层级循环：" + draft.code());
        evidence.put("HIERARCHY_CYCLE", Map.of("ancestors", ancestors.size(), "parentCode", parent));
    }

    private void business(DraftRow draft, Graph baseline) {
        String field;
        List<String> options;
        List<String> parentTypes = List.of(draft.type());
        switch (draft.type()) {
            case "PRODUCT", "LEGACY_PRODUCT" -> { field = "productTier"; options = List.of("产品线", "产品组", "基础产品"); }
            case "MARKET" -> { field = "marketClass"; options = List.of("客户", "渠道", "合作方"); }
            case "DOMAIN" -> { field = "cycle"; options = List.of("计划", "执行", "监督"); }
            case "PROCESS" -> {
                var kind = draft.attributes().path("processKind").asText("");
                if (!kind.isBlank()) {
                    Map<String, String> expected = Map.of("VALUE_STREAM", "L2", "ACTIVITY", "L3", "TASK", "L4");
                    check(expected.containsKey(kind), "PROCESS_KIND", "processKind 仅支持 VALUE_STREAM、ACTIVITY、TASK");
                    var level = draft.attributes().path("level");
                    check(level.isMissingNode() || expected.get(kind).equals(level.asText()),
                            "PROCESS_LEVEL", "流程类型 " + kind + " 对应层级 " + expected.get(kind));
                    parentTypes = "VALUE_STREAM".equals(kind) ? List.of("DOMAIN", "PROCESS") : List.of("PROCESS");
                }
                field = "level"; options = List.of("L1", "L2", "L3", "L4");
            }
            case "CAPABILITY" -> { field = "level"; options = List.of("L1", "L2", "L3", "L4"); }
            case "HIGH_REQUIREMENT", "STAKEHOLDER", "BUSINESS_ROLE", "BUSINESS_EVENT", "BUSINESS_OBJECT",
                    "ENTITY", "BUSINESS_COMPONENT", "TOPIC" -> { return; }
            default -> { field = "level"; options = List.of(); }
        }
        if (options.isEmpty()) {
            return;
        }
        var value = draft.attributes().path(field);
        int index = options.indexOf(value.asText());
        check(value.isMissingNode() || index >= 0, "BUSINESS_CLASSIFICATION", field + " 取值范围为 " + options);
        boolean ordered = field.equals("level") || field.equals("productTier");
        String parent = parentCode(draft.attributes());
        for (var other : baseline.nodes()) {
            if (!other.domain().equals(draft.domain()) || other.id().equals(draft.assetId())) continue;
            boolean above = other.code().equals(parent);
            if (!above && !draft.code().equals(parentCode(other.attributes()))) continue;
            check(parentTypes.contains(other.type()), "BUSINESS_PARENT",
                    "上级编码需引用 " + parentTypes + "，跨类型关联请使用出向关系");
            if (above && !parent.isEmpty() && !parentTypes.contains(other.type())) {
                continue;
            }
            int adjacent = options.indexOf(other.attributes().path(field).asText());
            if (ordered && index >= 0 && adjacent >= 0) {
                check(above ? adjacent + 1 == index : index + 1 == adjacent, "BUSINESS_LEVEL",
                        "与 " + other.code() + " 的上下级顺序不符，请按 " + options + " 逐级分解");
            }
        }
        evidence.put("BUSINESS_CLASSIFICATION", Map.of("field", field, "value", value.asText()));
    }

    private static String parentCode(JsonNode attributes) {
        return attributes.path("parentCode").asText("").strip().toUpperCase(Locale.ROOT);
    }

    private static boolean link(Map<String, Set<String>> graph, String source, String target) {
        return graph.computeIfAbsent(source, key -> new HashSet<>()).add(target);
    }

    private static Set<String> reachable(Map<String, Set<String>> graph, Set<String> roots) {
        var queue = new ArrayDeque<>(roots);
        var seen = new HashSet<String>();
        while (!queue.isEmpty()) {
            var next = queue.remove();
            if (seen.add(next)) queue.addAll(graph.getOrDefault(next, Set.of()));
        }
        return seen;
    }

    private void structure(JsonNode graph, String key) {
        check(graph.path("nodes").isArray() && !graph.path("nodes").isEmpty() && graph.path("edges").isArray(),
                key + "_STRUCTURE", key + " 图需包含非空 nodes 数组和 edges 数组");
        int index = 0;
        for (var node : graph.get("nodes")) {
            for (String axis : List.of("x", "y")) {
                var coordinate = node.get(axis);
                check(coordinate == null || (coordinate.isNumber() && Double.isFinite(coordinate.doubleValue())),
                        key + "_STRUCTURE", key + ".nodes[" + index + "]." + axis + " 必须为有限数值");
            }
            index++;
        }
        evidence.put(key + "_STRUCTURE", Map.of("nodes", graph.get("nodes").size(), "edges", graph.get("edges").size()));
    }

    private String required(JsonNode node, String field, String path) {
        var value = node.path(field);
        check(value.isTextual() && !value.asText().isBlank(), "GRAPH_FIELD", path + "." + field + " 必须为非空文本");
        return value.asText();
    }

    private String unique(JsonNode node, String field, String path, Set<String> values) {
        String value = required(node, field, path);
        String key = field.equals("name") ? value.strip().toLowerCase(Locale.ROOT) : value;
        check(values.add(key), "GRAPH_UNIQUE", path + "." + field + " 重复：" + value);
        return value;
    }

    private void flow(JsonNode graph) {
        structure(graph, "FLOW");
        var nodes = new HashSet<String>();
        var starts = new HashSet<String>();
        var ends = new HashSet<String>();
        for (var node : graph.get("nodes")) {
            String path = "flow.nodes[" + nodes.size() + "]";
            String id = unique(node, "id", path, nodes);
            required(node, "name", path);
            switch (required(node, "type", path)) {
                case "start" -> starts.add(id);
                case "end" -> ends.add(id);
                case "task", "gateway" -> { }
                default -> check(false, "FLOW_TYPE", path + " 节点类型无效");
            }
        }
        check(!starts.isEmpty() && !ends.isEmpty(), "FLOW_BOUNDARY", "流程必须包含开始和结束节点");
        var forward = new HashMap<String, Set<String>>();
        var reverse = new HashMap<String, Set<String>>();
        var edges = new HashSet<String>();
        for (var edge : graph.get("edges")) {
            String path = "flow.edges[" + edges.size() + "]";
            unique(edge, "id", path, edges);
            String from = required(edge, "from", path), to = required(edge, "to", path);
            check(nodes.contains(from) && nodes.contains(to) && !from.equals(to) && !ends.contains(from)
                    && !starts.contains(to) && link(forward, from, to), "FLOW_EDGE", path + " 引用无效、方向错误或连线重复");
            link(reverse, to, from);
        }
        var fromStart = reachable(forward, starts);
        var toEnd = reachable(reverse, ends);
        for (String node : nodes) {
            check(fromStart.contains(node) && toEnd.contains(node), "FLOW_REACHABILITY", "节点不在开始到结束的路径上：" + node);
        }
        evidence.put("FLOW_REACHABILITY", Map.of("starts", starts.size(), "ends", ends.size(), "reachable", nodes.size()));
    }

    private record Field(String node, String id) {}

    private void er(JsonNode graph) {
        structure(graph, "ER");
        var nodes = new HashSet<String>();
        var names = new HashSet<String>();
        var fields = new HashMap<Field, JsonNode>();
        int keys = 0;
        for (var node : graph.get("nodes")) {
            String path = "er.nodes[" + nodes.size() + "]";
            String id = unique(node, "id", path, nodes);
            unique(node, "name", path, names);
            check(node.path("fields").isArray() && !node.path("fields").isEmpty(), "ER_FIELDS", path + " 必须定义字段");
            var ids = new HashSet<String>();
            var labels = new HashSet<String>();
            int before = keys;
            for (var field : node.get("fields")) {
                String location = path + ".fields[" + ids.size() + "]";
                String fieldId = unique(field, "id", location, ids);
                unique(field, "name", location, labels);
                required(field, "type", location);
                check(field.path("pk").isBoolean(), "ER_PRIMARY_KEY", location + ".pk 必须为布尔值");
                if (field.get("pk").booleanValue()) keys++;
                fields.put(new Field(id, fieldId), field);
            }
            check(keys > before, "ER_PRIMARY_KEY", path + " 缺少主键");
        }
        evidence.put("ER_PRIMARY_KEY", Map.of("fields", fields.size(), "primaryKeys", keys));
        var edges = new HashSet<String>();
        var pairs = new HashSet<Set<Field>>();
        for (var edge : graph.get("edges")) {
            String path = "er.edges[" + edges.size() + "]";
            unique(edge, "id", path, edges);
            var source = new Field(required(edge, "source", path), required(edge, "sourceField", path));
            var target = new Field(required(edge, "target", path), required(edge, "targetField", path));
            var left = fields.get(source);
            var right = fields.get(target);
            check(left != null && right != null && !source.node().equals(target.node()), "ER_REFERENCE", path + " 实体或字段引用无效，禁止自引用");
            check(pairs.add(Set.of(source, target)), "ER_UNIQUE", path + " 重复关联同一对字段");
            String cardinality = required(edge, "cardinality", path);
            check(Set.of("1:1", "1:N", "N:M").contains(cardinality), "ER_CARDINALITY", path + " 基数必须是 1:1、1:N 或 N:M");
            check(left.get("pk").booleanValue() && (!cardinality.equals("N:M") || right.get("pk").booleanValue()),
                    "ER_FOREIGN_KEY", path + " 源字段须为主键，多对多须关联双方主键");
            if (!cardinality.equals("N:M")) {
                check(left.get("type").asText().strip().equalsIgnoreCase(right.get("type").asText().strip()),
                        "ER_FOREIGN_KEY", path + " 主外键类型不一致");
            }
        }
        evidence.put("ER_FOREIGN_KEY", edges.size());
    }
}
