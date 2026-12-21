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
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 流程模型按业务场景组织的只读查询服务。
 * 过滤规则全部基于字段结构（层级、类型、序号格式、说明占位），不依赖特定模型版本号；
 * L3 归属价值流以属性 valueStreamCode/valueStreamName 为准，不信任历史导入产生的 PART_OF 关系边。
 */
@Service
class ProcessScenarioService {
    private static final Pattern ORDER = Pattern.compile("\\d+(?:-\\d+)*");
    private static final Pattern L2_ORDER = Pattern.compile("\\d+");
    private static final Pattern L3_ORDER = Pattern.compile("\\d+(?:-\\d+){2,}");
    private static final Pattern L4_ORDER = Pattern.compile("\\d+(?:-\\d+){3,}");
    private static final Pattern FOLDER_PREFIX = Pattern.compile("^(\\d+)[-_]");
    private static final Pattern LEVEL_LABEL = Pattern.compile("^[\\p{IsHan}A-Za-z]{2,8}领域$");
    private static final List<String> INSTRUCTION_STARTS = List.of("填写", "说明", "示例", "采用", "动宾结构", "依据：", "按“", "按\"", "当前已确认", "释义");
    private static final List<String> INSTRUCTION_CONTAINS = List.of("必填", "命名，须", "《价值流清单》", "业务动作");
    private static final Pattern INSTRUCTION_NUMBERED = Pattern.compile("^\\d+[.、）)].*(必填|示例|说明|格式|选择).*");
    private static final Set<String> L4_SLIM_KEYS = Set.of("level", "topic", "processKind", "orderNo", "rawOrderNo",
            "flowName", "pds", "businessRole", "operationMode", "primaryEntity");
    private static final Set<String> ROLE_SLIM_KEYS = Set.of("topic", "domainName", "purpose", "definition");
    private static final Set<String> SUMMARY_TYPES = Set.of("PROCESS", "BUSINESS_ROLE");
    private static final Set<String> SCENARIO_TYPES = Set.of("PROCESS", "DOMAIN", "BUSINESS_ROLE");

    private final CoreData data;
    private final JdbcTemplate jdbc;
    private final boolean postgres;

    ProcessScenarioService(CoreData data) {
        this.data = data;
        this.jdbc = data.jdbc;
        Boolean pg = jdbc.execute((ConnectionCallback<Boolean>) connection ->
                connection.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT).contains("postgresql"));
        this.postgres = Boolean.TRUE.equals(pg);
    }

    private record Baseline(String id, boolean current) {}
    private record SummaryRow(String id, String code, String name, String type, int version, String status,
                              String topic, String domainName, String level, String processKind, String orderNo,
                              String valueStreamCode, String valueStreamName) {}

    private static final class Bucket {
        int valueStreams;
        int activities;
        int tasks;
        int roles;
        final List<String> activityIds = new ArrayList<>();
    }

    Baseline resolveBaseline(String org, String baselineId) {
        String current = data.baseline(org, false);
        if (baselineId == null || baselineId.isBlank()) {
            return new Baseline(current, current != null);
        }
        String id = CoreData.resourceId(baselineId.strip(), "baselineId");
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM eam_baseline WHERE org_id = ? AND id = ?",
                Integer.class, org, id);
        if (count == null || count == 0) {
            throw error(HttpStatus.NOT_FOUND, "Baseline not found");
        }
        return new Baseline(id, Objects.equals(id, current));
    }

    Map<String, Object> scenarios(CurrentUser actor, String baselineId) {
        String org = actor.orgId();
        Baseline baseline = resolveBaseline(org, baselineId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("baselineId", baseline.id());
        result.put("current", baseline.current());
        result.put("historical", baseline.id() != null && !baseline.current());
        Map<String, Object> totals = new LinkedHashMap<>();
        List<Map<String, Object>> scenarios = new ArrayList<>();
        if (baseline.id() == null) {
            result.put("totals", totals);
            result.put("scenarios", scenarios);
            return result;
        }
        List<SummaryRow> rows = summaryRows(org, baseline.id());
        Map<String, Bucket> buckets = new LinkedHashMap<>();
        for (SummaryRow row : rows) {
            if ("PROCESS".equals(row.type())) {
                if (!cleanProcess(row.name(), row.topic(), row.level(), row.processKind(), row.orderNo(),
                        row.valueStreamCode(), row.valueStreamName())) continue;
                Bucket bucket = buckets.computeIfAbsent(row.topic().strip(), key -> new Bucket());
                switch (row.level().strip()) {
                    case "L2" -> bucket.valueStreams++;
                    case "L3" -> {
                        bucket.activities++;
                        bucket.activityIds.add(row.id());
                    }
                    case "L4" -> bucket.tasks++;
                    default -> { }
                }
            } else if ("BUSINESS_ROLE".equals(row.type())) {
                if (!cleanRole(row.name(), row.topic(), row.domainName())) continue;
                buckets.computeIfAbsent(row.topic().strip(), key -> new Bucket()).roles++;
            }
        }
        Map<String, Integer> diagramCounts = baseline.current() ? diagramCounts(org) : Map.of();
        Map<String, Integer> orderByTopic = scenarioOrders(org, baseline.id());
        List<String> topics = new ArrayList<>(buckets.keySet());
        topics.sort((left, right) -> {
            int lo = orderByTopic.getOrDefault(left, Integer.MAX_VALUE);
            int ro = orderByTopic.getOrDefault(right, Integer.MAX_VALUE);
            if (lo != ro) return Integer.compare(lo, ro);
            return left.compareTo(right);
        });
        int totalValueStreams = 0, totalActivities = 0, totalTasks = 0, totalRoles = 0;
        int totalDiagrams = 0, totalCovered = 0;
        for (String topic : topics) {
            Bucket bucket = buckets.get(topic);
            Integer explicit = orderByTopic.get(topic);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("topic", topic);
            item.put("order", explicit != null ? formatOrder(explicit) : null);
            item.put("valueStreams", bucket.valueStreams);
            item.put("activities", bucket.activities);
            item.put("tasks", bucket.tasks);
            item.put("roles", bucket.roles);
            if (baseline.current()) {
                int diagrams = 0, covered = 0;
                for (String id : bucket.activityIds) {
                    int count = diagramCounts.getOrDefault(id, 0);
                    if (count > 0) {
                        covered++;
                        diagrams += count;
                    }
                }
                item.put("diagrams", diagrams);
                item.put("coveredActivities", covered);
                item.put("missingDiagramActivities", bucket.activities - covered);
                totalDiagrams += diagrams;
                totalCovered += covered;
            } else {
                item.put("diagrams", null);
                item.put("coveredActivities", null);
                item.put("missingDiagramActivities", null);
            }
            totalValueStreams += bucket.valueStreams;
            totalActivities += bucket.activities;
            totalTasks += bucket.tasks;
            totalRoles += bucket.roles;
            scenarios.add(item);
        }
        totals.put("scenarios", scenarios.size());
        totals.put("valueStreams", totalValueStreams);
        totals.put("activities", totalActivities);
        totals.put("tasks", totalTasks);
        totals.put("roles", totalRoles);
        totals.put("diagrams", baseline.current() ? totalDiagrams : null);
        totals.put("coveredActivities", baseline.current() ? totalCovered : null);
        result.put("totals", totals);
        result.put("scenarios", scenarios);
        return result;
    }

    private String formatOrder(int order) {
        return order >= 100 ? String.valueOf(order) : String.format(Locale.ROOT, "%02d", order);
    }

    Map<String, Object> scenario(CurrentUser actor, String baselineId, String rawTopic) {
        String topic = rawTopic == null ? "" : rawTopic.strip();
        if (topic.isBlank() || topic.length() > 200) {
            throw error(HttpStatus.BAD_REQUEST, "topic must be non-blank and at most 200 characters");
        }
        String org = actor.orgId();
        Baseline baseline = resolveBaseline(org, baselineId);
        if (baseline.id() == null) throw error(HttpStatus.NOT_FOUND, "Scenario not found");
        List<Asset> assets = loadScenarioAssets(org, baseline.id(), topic);
        List<Asset> valueStreams = new ArrayList<>();
        List<Asset> activities = new ArrayList<>();
        List<Asset> tasks = new ArrayList<>();
        List<Asset> roles = new ArrayList<>();
        Asset domain = null;
        for (Asset asset : assets) {
            if (asset.attributes() == null) continue;
            if ("PROCESS".equals(asset.type())) {
                JsonNode attrs = asset.attributes();
                String level = text(attrs, "level");
                if (!cleanProcess(asset.name(), text(attrs, "topic"), level, text(attrs, "processKind"),
                        text(attrs, "orderNo"), text(attrs, "valueStreamCode"), text(attrs, "valueStreamName"))) continue;
                switch (level) {
                    case "L2" -> valueStreams.add(asset);
                    case "L3" -> activities.add(asset);
                    case "L4" -> tasks.add(asset);
                    default -> { }
                }
            } else if ("DOMAIN".equals(asset.type())) {
                if (cleanDomain(asset) && topic.equals(text(asset.attributes(), "topic").strip())) {
                    if (domain == null || preferDomain(asset, domain)) domain = asset;
                }
            } else if ("BUSINESS_ROLE".equals(asset.type())) {
                if (cleanRole(asset.name(), text(asset.attributes(), "topic"), text(asset.attributes(), "domainName"))
                        && topic.equals(text(asset.attributes(), "topic").strip())) {
                    roles.add(asset);
                }
            }
        }
        Comparator<Asset> orderComparator = ProcessScenarioService::compareOrder;
        valueStreams.sort(orderComparator);
        activities.sort(orderComparator);
        tasks.sort(orderComparator);
        roles.sort(Comparator.comparing(Asset::name).thenComparing(Asset::code));
        Map<String, Integer> orderByTopic = scenarioOrders(org, baseline.id());
        Integer explicitOrder = orderByTopic.get(topic);

        Map<String, String> valueStreamIds = new HashMap<>();
        Map<String, String> valueStreamNames = new HashMap<>();
        for (Asset stream : valueStreams) {
            putLookup(valueStreamIds, stream.code().strip(), stream.id());
            putLookup(valueStreamIds, stream.id(), stream.id());
            putLookup(valueStreamIds, text(stream.attributes(), "standardCode").strip(), stream.id());
            String streamCode = text(stream.attributes(), "streamCode").strip();
            if (!"/".equals(streamCode)) putLookup(valueStreamIds, streamCode, stream.id());
            putLookup(valueStreamNames, stream.name().strip(), stream.id());
        }
        Map<String, String> activityIds = new HashMap<>();
        Map<String, String> activityOrders = new HashMap<>();
        for (Asset activity : activities) {
            activityIds.put(activity.id(), activity.id());
            String orderNo = text(activity.attributes(), "orderNo");
            if (!orderNo.isEmpty()) activityOrders.putIfAbsent(orderNo, activity.id());
        }
        Set<String> sourceIds = new LinkedHashSet<>();
        for (Asset activity : activities) sourceIds.add(activity.id());
        for (Asset task : tasks) sourceIds.add(task.id());
        Map<String, List<String>> partOf = partOfTargets(org, baseline.id(), sourceIds);
        Map<String, Integer> diagramCounts = baseline.current() ? diagramCounts(org) : Map.of();
        int activityCovered = 0, activityDiagrams = 0;

        List<Asset> valueStreamView = new ArrayList<>();
        for (Asset stream : valueStreams) {
            ObjectNode out = copyScalars(stream.attributes(), null);
            valueStreamView.add(withAttributes(stream, out));
        }
        List<Asset> activityView = new ArrayList<>();
        for (Asset activity : activities) {
            JsonNode attrs = activity.attributes();
            String streamCode = text(attrs, "valueStreamCode").strip();
            String streamName = text(attrs, "valueStreamName").strip();
            String parentId = null;
            if (!streamCode.isBlank() && !"/".equals(streamCode)) parentId = valueStreamIds.get(streamCode);
            if (parentId == null && !streamName.isBlank()) parentId = valueStreamNames.get(streamName);
            if (parentId == null) {
                for (String target : partOf.getOrDefault(activity.id(), List.of())) {
                    if (valueStreamIds.containsKey(target)) { parentId = target; break; }
                }
            }
            ObjectNode out = copyScalars(attrs, null);
            out.put("hasModelDiagram", hasModelDiagram(attrs));
            if (parentId != null) out.put("valueStreamId", parentId);
            int count = baseline.current() ? diagramCounts.getOrDefault(activity.id(), 0) : 0;
            if (baseline.current()) {
                out.put("diagramCount", count);
                activityDiagrams += count;
                if (count > 0) activityCovered++;
            }
            activityView.add(withAttributes(activity, out));
        }
        List<Asset> taskView = new ArrayList<>();
        for (Asset task : tasks) {
            JsonNode attrs = task.attributes();
            String orderNo = text(attrs, "orderNo");
            String parentId = null;
            int split = orderNo.lastIndexOf('-');
            if (split > 0) parentId = activityOrders.get(orderNo.substring(0, split));
            if (parentId == null) {
                for (String target : partOf.getOrDefault(task.id(), List.of())) {
                    if (activityIds.containsKey(target)) { parentId = target; break; }
                }
            }
            ObjectNode out = copyScalars(attrs, L4_SLIM_KEYS);
            if (parentId != null) out.put("parentId", parentId);
            taskView.add(withAttributes(task, out));
        }
        List<Asset> roleView = new ArrayList<>();
        for (Asset role : roles) {
            roleView.add(withAttributes(role, copyScalars(role.attributes(), ROLE_SLIM_KEYS)));
        }
        Asset domainView = null;
        if (domain != null) domainView = withAttributes(domain, copyScalars(domain.attributes(), null));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("baselineId", baseline.id());
        result.put("current", baseline.current());
        result.put("historical", !baseline.current());
        result.put("topic", topic);
        result.put("order", explicitOrder != null ? formatOrder(explicitOrder) : null);
        result.put("domain", domainView);
        result.put("valueStreams", valueStreamView);
        result.put("activities", activityView);
        result.put("tasks", taskView);
        result.put("roles", roleView);
        Map<String, Object> diagram = new LinkedHashMap<>();
        diagram.put("available", baseline.current());
        if (baseline.current()) {
            diagram.put("total", activityDiagrams);
            diagram.put("coveredActivities", activityCovered);
            diagram.put("missingActivities", activities.size() - activityCovered);
        } else {
            diagram.put("total", null);
            diagram.put("coveredActivities", null);
            diagram.put("missingActivities", null);
        }
        result.put("diagram", diagram);
        return result;
    }

    Asset asset(CurrentUser actor, String baselineId, String rawId) {
        String org = actor.orgId();
        String assetId = CoreData.resourceId(rawId, "assetId");
        Baseline baseline = resolveBaseline(org, baselineId);
        if (baseline.id() == null) throw error(HttpStatus.NOT_FOUND, "Asset not found");
        return one(jdbc.query("""
                SELECT a.id, a.org_id, a.code, a.domain, a.asset_type, v.asset_name, v.status, v.version_number,
                    v.attributes_json, v.created_at
                FROM eam_baseline_member m
                JOIN eam_asset a ON a.org_id = m.org_id AND a.id = m.asset_id
                JOIN eam_asset_version v ON v.org_id = m.org_id AND v.asset_id = m.asset_id
                    AND v.version_number = m.version_number
                WHERE m.org_id = ? AND m.baseline_id = ? AND m.asset_id = ?
                """, (rs, row) -> mapAsset(rs), org, baseline.id(), assetId), "Asset");
    }

    private Asset one(List<Asset> values, String label) {
        return values.stream().findFirst().orElseThrow(() -> error(HttpStatus.NOT_FOUND, label + " not found"));
    }

    private boolean preferDomain(Asset candidate, Asset current) {
        int left = text(candidate.attributes(), "definition").isBlank() ? 0 : 1;
        int right = text(current.attributes(), "definition").isBlank() ? 0 : 1;
        if (left != right) return left > right;
        int code = candidate.code().compareTo(current.code());
        return code != 0 ? code < 0 : candidate.id().compareTo(current.id()) < 0;
    }

    private Asset withAttributes(Asset asset, ObjectNode attributes) {
        return new Asset(asset.id(), asset.code(), asset.name(), asset.domain(), asset.type(), asset.status(),
                asset.version(), asset.orgId(), attributes, asset.updatedAt());
    }

    private static boolean hasModelDiagram(JsonNode attrs) {
        JsonNode flow = attrs == null ? null : attrs.get("flow");
        return flow != null && flow.isObject() && flow.path("nodes").isArray() && !flow.path("nodes").isEmpty()
                && flow.path("edges").isArray() && !flow.path("edges").isEmpty();
    }

    private ObjectNode copyScalars(JsonNode attrs, Set<String> keys) {
        ObjectNode out = data.json.createObjectNode();
        if (attrs == null || !attrs.isObject()) return out;
        if (keys == null) {
            attrs.fields().forEachRemaining(entry -> {
                if ("flow".equals(entry.getKey()) || entry.getValue() == null || entry.getValue().isNull()) return;
                out.set(entry.getKey(), entry.getValue().deepCopy());
            });
        } else {
            for (String key : keys) {
                JsonNode value = attrs.get(key);
                if (value != null && !value.isNull()) out.set(key, value.deepCopy());
            }
        }
        return out;
    }

    private List<Asset> loadScenarioAssets(String org, String baseline, String topic) {
        if (postgres) {
            return jdbc.query("""
                    SELECT a.id, a.org_id, a.code, a.domain, a.asset_type, v.asset_name, v.status, v.version_number,
                        v.attributes_json, v.created_at
                    FROM eam_baseline_member m
                    JOIN eam_asset a ON a.org_id = m.org_id AND a.id = m.asset_id
                    JOIN eam_asset_version v ON v.org_id = m.org_id AND v.asset_id = m.asset_id
                        AND v.version_number = m.version_number
                    WHERE m.org_id = ? AND m.baseline_id = ? AND a.domain = 'BUSINESS'
                        AND a.asset_type IN ('PROCESS', 'DOMAIN', 'BUSINESS_ROLE')
                        AND btrim(CAST(v.attributes_json AS jsonb) ->> 'topic') = ?
                    ORDER BY a.asset_type, a.code, a.id
                    """, (rs, row) -> mapAsset(rs), org, baseline, topic);
        }
        List<Asset> all = loadTypedAssets(org, baseline, SCENARIO_TYPES);
        return all.stream().filter(asset -> topic.equals(text(asset.attributes(), "topic").strip())).toList();
    }

    private static void putLookup(Map<String, String> map, String key, String id) {
        if (!key.isBlank()) map.putIfAbsent(key, id);
    }

    private List<Asset> loadTypedAssets(String org, String baseline, Collection<String> types) {
        String marks = String.join(",", Collections.nCopies(types.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(org);
        args.add(baseline);
        args.addAll(types);
        return jdbc.query("""
                SELECT a.id, a.org_id, a.code, a.domain, a.asset_type, v.asset_name, v.status, v.version_number,
                    v.attributes_json, v.created_at
                FROM eam_baseline_member m
                JOIN eam_asset a ON a.org_id = m.org_id AND a.id = m.asset_id
                JOIN eam_asset_version v ON v.org_id = m.org_id AND v.asset_id = m.asset_id
                    AND v.version_number = m.version_number
                WHERE m.org_id = ? AND m.baseline_id = ? AND a.domain = 'BUSINESS'
                    AND a.asset_type IN (""" + marks + ") ORDER BY a.asset_type, a.code, a.id",
                (rs, row) -> mapAsset(rs), args.toArray());
    }

    private Asset mapAsset(ResultSet rs) throws SQLException {
        String type = rs.getString("asset_type");
        JsonNode attrs = data.attributes(rs.getString("attributes_json"), type, "");
        return new Asset(rs.getString("id"), rs.getString("code"), rs.getString("asset_name"), rs.getString("domain"),
                type, rs.getString("status"), rs.getInt("version_number"), rs.getString("org_id"), attrs,
                rs.getObject("created_at", OffsetDateTime.class));
    }

    private List<SummaryRow> summaryRows(String org, String baseline) {
        if (postgres) {
            return jdbc.query("""
                    WITH src AS MATERIALIZED (
                        SELECT a.id, a.code, a.asset_type, v.asset_name AS name, v.version_number, v.status,
                            CAST(v.attributes_json AS jsonb) AS doc
                        FROM eam_baseline_member m
                        JOIN eam_asset a ON a.org_id = m.org_id AND a.id = m.asset_id
                        JOIN eam_asset_version v ON v.org_id = m.org_id AND v.asset_id = m.asset_id
                            AND v.version_number = m.version_number
                        WHERE m.org_id = ? AND m.baseline_id = ? AND a.domain = 'BUSINESS'
                            AND a.asset_type IN ('PROCESS', 'BUSINESS_ROLE')
                    )
                    SELECT id, code, asset_type, name, version_number, status,
                        doc ->> 'topic' AS topic, doc ->> 'domainName' AS domain_name,
                        doc ->> 'level' AS level, doc ->> 'processKind' AS process_kind,
                        doc ->> 'orderNo' AS order_no, doc ->> 'valueStreamCode' AS value_stream_code,
                        doc ->> 'valueStreamName' AS value_stream_name
                    FROM src ORDER BY asset_type, code, id
                    """, (rs, row) -> new SummaryRow(rs.getString("id"), rs.getString("code"), rs.getString("name"),
                    rs.getString("asset_type"), rs.getInt("version_number"), rs.getString("status"),
                    rs.getString("topic"), rs.getString("domain_name"), rs.getString("level"),
                    rs.getString("process_kind"), rs.getString("order_no"), rs.getString("value_stream_code"),
                    rs.getString("value_stream_name")), org, baseline);
        }
        List<Asset> assets = loadTypedAssets(org, baseline, SUMMARY_TYPES);
        List<SummaryRow> rows = new ArrayList<>();
        for (Asset asset : assets) {
            JsonNode attrs = asset.attributes();
            rows.add(new SummaryRow(asset.id(), asset.code(), asset.name(), asset.type(), asset.version(), asset.status(),
                    text(attrs, "topic"), text(attrs, "domainName"), text(attrs, "level"), text(attrs, "processKind"),
                    text(attrs, "orderNo"), text(attrs, "valueStreamCode"), text(attrs, "valueStreamName")));
        }
        return rows;
    }

    static boolean cleanProcess(String name, String topic, String level, String processKind, String orderNo,
                                String valueStreamCode, String valueStreamName) {
        String safeName = name == null ? "" : name.strip();
        String safeTopic = topic == null ? "" : topic.strip();
        if (safeTopic.isEmpty() || safeName.isEmpty() || instruction(safeName) || instruction(safeTopic)) return false;
        String kind = processKind == null ? "" : processKind.strip();
        String order = orderNo == null ? "" : orderNo.strip();
        if (!ORDER.matcher(order).matches()) return false;
        String lv = level == null ? "" : level.strip();
        return switch (lv) {
            case "L2" -> "VALUE_STREAM".equals(kind) && L2_ORDER.matcher(order).matches();
            case "L3" -> "ACTIVITY".equals(kind) && L3_ORDER.matcher(order).matches()
                    && !(trim(valueStreamCode).isEmpty() && trim(valueStreamName).isEmpty());
            case "L4" -> "TASK".equals(kind) && L4_ORDER.matcher(order).matches();
            default -> false;
        };
    }

    static boolean cleanDomain(Asset asset) {
        JsonNode attrs = asset.attributes();
        if (attrs == null) return false;
        String topic = text(attrs, "topic").strip();
        String name = asset.name() == null ? "" : asset.name().strip();
        String level = text(attrs, "domainLevelName").strip();
        return !topic.isEmpty() && name.equals(topic) && !instruction(name)
                && !level.isEmpty() && LEVEL_LABEL.matcher(level).matches();
    }

    static boolean cleanRole(String name, String topic, String domainName) {
        String safeName = name == null ? "" : name.strip();
        String safeTopic = trim(topic).strip();
        String safeDomain = trim(domainName).strip();
        return !safeName.isEmpty() && !safeTopic.isEmpty() && safeTopic.equals(safeDomain)
                && !instruction(safeName) && !instruction(safeTopic);
    }

    static boolean instruction(String text) {
        String value = trim(text).strip();
        if (value.isEmpty()) return true;
        for (String start : INSTRUCTION_STARTS) if (value.startsWith(start)) return true;
        for (String part : INSTRUCTION_CONTAINS) if (value.contains(part)) return true;
        return INSTRUCTION_NUMBERED.matcher(value).matches();
    }

    private static String trim(String value) {
        return value == null ? "" : value;
    }

    private static String text(JsonNode attrs, String key) {
        if (attrs == null) return "";
        JsonNode node = attrs.get(key);
        return node == null || node.isNull() ? "" : node.asText("");
    }

    private Map<String, Integer> diagramCounts(String org) {
        Map<String, Integer> counts = new HashMap<>();
        jdbc.query("""
                SELECT asset_id, COUNT(*) AS diagram_count FROM eam_process_diagram
                WHERE org_id = ? AND asset_id IS NOT NULL GROUP BY asset_id
                """, rs -> {
            counts.put(rs.getString(1), rs.getInt(2));
        }, org);
        return counts;
    }

    private Map<String, List<String>> partOfTargets(String org, String baseline, Collection<String> sourceIds) {
        if (sourceIds.isEmpty()) return Map.of();
        String marks = String.join(",", Collections.nCopies(sourceIds.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(baseline);
        args.add(org);
        args.addAll(sourceIds);
        Map<String, List<String>> result = new HashMap<>();
        jdbc.query("""
                SELECT r.source_id, r.target_id FROM eam_relation_version r
                JOIN eam_baseline_member sm ON sm.org_id = r.org_id AND sm.baseline_id = ?
                    AND sm.asset_id = r.source_id AND sm.version_number = r.source_version
                JOIN eam_baseline_member tm ON tm.org_id = r.org_id AND tm.baseline_id = sm.baseline_id
                    AND tm.asset_id = r.target_id
                WHERE r.org_id = ? AND r.relation_type = 'PART_OF' AND r.source_id IN (""" + marks + """
                ) ORDER BY r.source_id, r.target_id
                """, rs -> {
            result.computeIfAbsent(rs.getString(1), key -> new ArrayList<>()).add(rs.getString(2));
        }, args.toArray());
        return result;
    }

    private Map<String, Integer> scenarioOrders(String org, String baseline) {
        Map<String, Integer> orders = new HashMap<>();
        jdbc.query("""
                SELECT DISTINCT sf.topic, sf.relative_path FROM eam_source_file sf
                JOIN eam_import_batch b ON b.org_id = sf.org_id AND b.id = sf.batch_id
                WHERE sf.org_id = ? AND b.published_baseline_id = ?
                """, rs -> {
            String topic = rs.getString(1);
            String path = rs.getString(2);
            if (topic == null || topic.isBlank() || path == null) return;
            Integer order = pathOrder(path);
            if (order == null) return;
            orders.merge(topic.strip(), order, Math::min);
        }, org, baseline);
        return orders;
    }

    static Integer pathOrder(String relativePath) {
        if (relativePath == null) return null;
        String[] segments = relativePath.replace('\\', '/').split("/");
        for (int i = segments.length - 2; i >= 0; i--) {
            Matcher matcher = FOLDER_PREFIX.matcher(segments[i].strip());
            if (matcher.find()) {
                try {
                    return Integer.parseInt(matcher.group(1));
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private static int compareOrder(Asset left, Asset right) {
        int compared = compareOrderNo(text(left.attributes(), "orderNo"), text(right.attributes(), "orderNo"));
        if (compared != 0) return compared;
        compared = left.name().compareTo(right.name());
        return compared != 0 ? compared : left.code().compareTo(right.code());
    }

    static int compareOrderNo(String left, String right) {
        String[] a = left.split("-");
        String[] b = right.split("-");
        int length = Math.min(a.length, b.length);
        for (int i = 0; i < length; i++) {
            long x = parseLong(a[i]);
            long y = parseLong(b[i]);
            if (x != y) return Long.compare(x, y);
        }
        if (a.length != b.length) return Integer.compare(a.length, b.length);
        return left.compareTo(right);
    }

    private static long parseLong(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            return Long.MAX_VALUE;
        }
    }
}
