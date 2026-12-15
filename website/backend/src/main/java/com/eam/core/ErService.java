package com.eam.core;

import static com.eam.core.CoreData.error;
import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.NOT_FOUND;

import com.eam.security.Access.CurrentUser;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.imageio.ImageIO;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;

@Service
class ErService {
    private final CoreData data;
    private final JdbcTemplate jdbc;
    private final ErImportService imports;

    ErService(CoreData data, ErImportService imports) {
        this.data = data;
        this.jdbc = data.jdbc;
        this.imports = imports;
    }

    String baseline(String org, String requested) {
        if (requested != null && !requested.isBlank()) return CoreData.resourceId(requested, "baselineId");
        return data.baseline(org, false);
    }

    private List<Map<String, Object>> selectedMembers(String org, String baseline, String kind) {
        if (baseline == null) return List.of();
        return jdbc.query("""
                SELECT o.id AS object_id, o.kind, o.stable_key, o.owner_id, o.target_id, m.version_no, v.name, v.payload_json, v.payload_hash, v.created_at
                FROM eam_er_baseline_member m
                JOIN eam_er_object o ON o.org_id = m.org_id AND o.id = m.object_id
                JOIN eam_er_version v ON v.org_id = m.org_id AND v.object_id = m.object_id AND v.version_no = m.version_no
                WHERE m.org_id = ? AND m.baseline_id = ? AND m.object_kind = ?
                ORDER BY v.name, o.id
                """, (rs, row) -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", rs.getString("object_id"));
            map.put("kind", rs.getString("kind"));
            map.put("stableKey", rs.getString("stable_key"));
            map.put("ownerId", rs.getString("owner_id"));
            map.put("targetId", rs.getString("target_id"));
            map.put("version", rs.getInt("version_no"));
            map.put("name", rs.getString("name"));
            map.put("payloadHash", rs.getString("payload_hash"));
            map.put("createdAt", rs.getObject("created_at", OffsetDateTime.class));
            map.put("payload", data.decode(rs.getString("payload_json"), Map.class));
            return map;
        }, org, baseline, kind);
    }

    Map<String, Object> diagrams(CurrentUser actor, String requestedBaseline, Map<String, String> params) {
        String org = actor.orgId();
        String baseline = baseline(org, requestedBaseline);
        List<Map<String, Object>> all = new ArrayList<>();
        for (Map<String, Object> row : selectedMembers(org, baseline, "DIAGRAM")) {
            Map<String, Object> payload = castMap(row.remove("payload"));
            Map<String, Object> summary = new LinkedHashMap<>(row);
            summary.put("topic", payload.get("topic"));
            summary.put("sourceFileName", payload.get("sourceFileName"));
            summary.put("sourceSha256", payload.get("sourceSha256"));
            summary.put("stats", payload.get("stats"));
            summary.put("pageCount", payload.get("pages") instanceof List<?> list ? list.size() : 0);
            all.add(summary);
        }
        return paginate(filter(all, params), params);
    }

    Map<String, Object> diagram(CurrentUser actor, String requestedBaseline, String id) {
        String org = actor.orgId();
        String baseline = baseline(org, requestedBaseline);
        Map<String, Object> found = selectedMembers(org, baseline, "DIAGRAM").stream().filter(row -> id.equals(row.get("id"))).findFirst()
                .orElseThrow(() -> error(NOT_FOUND, "当前基线中不存在该 ER 图纸"));
        Map<String, Object> result = new LinkedHashMap<>(found);
        result.put("baselineId", baseline);
        // Add diagnostics of selected entity details without mutating stored payload.
        Map<String, Object> payload = castMap(found.get("payload"));
        List<Map<String, Object>> pages = new ArrayList<>();
        for (Object rawPage : (List<?>) payload.getOrDefault("pages", List.of())) pages.add(castMap(rawPage));
        result.put("pages", pages);
        return result;
    }

    List<Map<String, Object>> versions(CurrentUser actor, String diagramId) {
        String org = actor.orgId();
        return jdbc.query("""
                SELECT v.version_no, v.name, v.created_at, v.batch_id, v.payload_hash, v.payload_json
                FROM eam_er_version v WHERE v.org_id = ? AND v.object_id = ? AND v.status = 'ACTIVE' ORDER BY v.version_no DESC
                """, (rs, row) -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("version", rs.getInt("version_no"));
            map.put("name", rs.getString("name"));
            map.put("createdAt", rs.getObject("created_at", OffsetDateTime.class));
            map.put("batchId", rs.getString("batch_id"));
            map.put("payloadHash", rs.getString("payload_hash"));
            Map<String, Object> payload = castMap(data.node(rs.getString("payload_json")));
            map.put("stats", payload.get("stats"));
            map.put("topic", payload.get("topic"));
            return map;
        }, org, diagramId);
    }

    Map<String, Object> diff(CurrentUser actor, String diagramId, String fromBaseline, String toBaseline) {
        String org = actor.orgId();
        String from = baseline(org, fromBaseline), to = baseline(org, toBaseline);
        Map<String, Object> a = selectedMembers(org, from, "DIAGRAM").stream().filter(r -> diagramId.equals(r.get("id"))).findFirst().map(r -> castMap(r.get("payload"))).orElse(Map.of());
        Map<String, Object> b = selectedMembers(org, to, "DIAGRAM").stream().filter(r -> diagramId.equals(r.get("id"))).findFirst().map(r -> castMap(r.get("payload"))).orElse(Map.of());
        Map<String, Map<String, Object>> aCards = cardsByEntity(a), bCards = cardsByEntity(b);
        List<Map<String, Object>> addedEntities = new ArrayList<>(), removedEntities = new ArrayList<>(), changedFields = new ArrayList<>(), changedRelations = new ArrayList<>();
        for (var e : bCards.entrySet()) if (!aCards.containsKey(e.getKey())) addedEntities.add(Map.of("id", e.getKey(), "name", e.getValue().get("title")));
        for (var e : aCards.entrySet()) if (!bCards.containsKey(e.getKey())) removedEntities.add(Map.of("id", e.getKey(), "name", e.getValue().get("title")));
        for (var e : bCards.entrySet()) {
            if (!aCards.containsKey(e.getKey())) continue;
            Map<String, Map<String, Object>> af = fieldsByName(aCards.get(e.getKey())), bf = fieldsByName(e.getValue());
            for (var f : bf.entrySet()) {
                if (!af.containsKey(f.getKey())) changedFields.add(Map.of("entityId", e.getKey(), "entityName", e.getValue().get("title"), "field", f.getValue().get("name"), "change", "ADDED"));
                else if (!Objects.equals(af.get(f.getKey()).get("pk"), f.getValue().get("pk")) || !Objects.equals(af.get(f.getKey()).get("fk"), f.getValue().get("fk"))) {
                    changedFields.add(Map.of("entityId", e.getKey(), "entityName", e.getValue().get("title"), "field", f.getValue().get("name"), "change", "MODIFIED",
                            "before", Map.of("pk", af.get(f.getKey()).get("pk"), "fk", af.get(f.getKey()).get("fk")),
                            "after", Map.of("pk", f.getValue().get("pk"), "fk", f.getValue().get("fk"))));
                }
            }
            for (var f : af.entrySet()) if (!bf.containsKey(f.getKey())) changedFields.add(Map.of("entityId", e.getKey(), "entityName", aCards.get(e.getKey()).get("title"), "field", f.getValue().get("name"), "change", "REMOVED_FROM_DISPLAY"));
        }
        Map<String, Map<String, Object>> ae = edgesByIdentity(a), be = edgesByIdentity(b);
        for (var e : be.entrySet()) if (!ae.containsKey(e.getKey())) changedRelations.add(Map.of("key", e.getKey(), "change", "ADDED", "value", e.getValue()));
        for (var e : ae.entrySet()) if (!be.containsKey(e.getKey())) changedRelations.add(Map.of("key", e.getKey(), "change", "REMOVED_FROM_DISPLAY", "value", e.getValue()));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("diagramId", diagramId);
        result.put("fromBaselineId", from);
        result.put("toBaselineId", to);
        result.put("addedEntities", addedEntities);
        result.put("removedEntities", removedEntities);
        result.put("changedFields", changedFields);
        result.put("changedRelations", changedRelations);
        result.put("layoutChanged", !Objects.equals(hash(a), hash(b)));
        return result;
    }

    private static Map<String, Object> hash(Map<String, Object> map) {
        return Map.of("hash", ErImportService.sha256(new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(map).toString().getBytes(StandardCharsets.UTF_8)));
    }

    private static Map<String, Map<String, Object>> cardsByEntity(Map<String, Object> payload) {
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        for (Object rawPage : (List<?>) payload.getOrDefault("pages", List.of())) {
            for (Object rawCard : (List<?>) castMap(rawPage).getOrDefault("cards", List.of())) {
                Map<String, Object> card = castMap(rawCard);
                String id = card.get("entityId") == null ? "name:" + ErParser.norm(String.valueOf(card.get("title"))) : String.valueOf(card.get("entityId"));
                result.putIfAbsent(id, card);
            }
        }
        return result;
    }

    private static Map<String, Map<String, Object>> fieldsByName(Map<String, Object> card) {
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        for (Object raw : (List<?>) card.getOrDefault("fields", List.of())) {
            Map<String, Object> field = castMap(raw);
            result.putIfAbsent(ErParser.norm(String.valueOf(field.get("name"))), field);
        }
        return result;
    }

    private static Map<String, Map<String, Object>> edgesByIdentity(Map<String, Object> payload) {
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        for (Object rawPage : (List<?>) payload.getOrDefault("pages", List.of())) {
            for (Object rawEdge : (List<?>) castMap(rawPage).getOrDefault("edges", List.of())) {
                Map<String, Object> edge = castMap(rawEdge);
                if (!Boolean.TRUE.equals(edge.get("entityEdge"))) continue;
                String key = edge.get("sourceKey") + "->" + edge.get("targetKey") + ":" + ErParser.norm(String.valueOf(edge.get("label")));
                result.putIfAbsent(key, edge);
            }
        }
        return result;
    }

    Map<String, Object> attributes(CurrentUser actor, String requestedBaseline, Map<String, String> params) {
        String org = actor.orgId();
        String baseline = baseline(org, requestedBaseline);
        String entityId = params.get("entityId");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> row : selectedMembers(org, baseline, "ATTRIBUTE")) {
            Map<String, Object> payload = castMap(row.remove("payload"));
            String rowEntityId = payload.get("entityId") == null ? String.valueOf(row.get("ownerId")) : String.valueOf(payload.get("entityId"));
            if (entityId != null && !entityId.isBlank() && !entityId.equals(rowEntityId)) continue;
            Map<String, Object> flat = new LinkedHashMap<>();
            flat.put("id", row.get("id"));
            flat.put("version", row.get("version"));
            flat.put("entityId", rowEntityId);
            flat.put("name", payload.get("name"));
            flat.put("pk", payload.get("pk"));
            flat.put("fk", payload.get("fk"));
            flat.put("ordinal", payload.get("ordinal"));
            flat.put("type", payload.get("type"));
            flat.put("definition", payload.get("definition"));
            flat.put("valueScope", payload.get("valueScope"));
            flat.put("standard", payload.get("standard"));
            flat.put("sensitiveLevel", payload.get("sensitiveLevel"));
            flat.put("sourceOccurrences", payload.get("sourceOccurrences"));
            flat.put("baselineId", baseline);
            rows.add(flat);
        }
        rows.sort(Comparator.comparing((Map<String, Object> row) -> String.valueOf(row.get("entityId"))).thenComparingInt(row -> number(row.get("ordinal"))));
        return paginate(filter(rows, params), params);
    }

    Map<String, Object> keys(CurrentUser actor, String requestedBaseline, Map<String, String> params) {
        String org = actor.orgId();
        String baseline = baseline(org, requestedBaseline);
        String entityId = params.get("entityId");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> row : selectedMembers(org, baseline, "KEY")) {
            Map<String, Object> payload = castMap(row.remove("payload"));
            String rowEntityId = payload.get("entityId") == null ? String.valueOf(row.get("ownerId")) : String.valueOf(payload.get("entityId"));
            if (entityId != null && !entityId.isBlank() && !entityId.equals(rowEntityId)) continue;
            Map<String, Object> flat = new LinkedHashMap<>();
            flat.put("id", row.get("id"));
            flat.put("version", row.get("version"));
            flat.put("entityId", rowEntityId);
            flat.put("keyKind", payload.get("keyKind"));
            flat.put("name", payload.get("name"));
            flat.put("attributes", payload.get("attributes"));
            flat.put("targetEntityId", payload.get("targetEntityId"));
            flat.put("targetAttributes", payload.get("targetAttributes"));
            flat.put("confirmationState", payload.get("confirmationState"));
            flat.put("baselineId", baseline);
            rows.add(flat);
        }
        return paginate(filter(rows, params), params);
    }

    Map<String, Object> relations(CurrentUser actor, String requestedBaseline, Map<String, String> params) {
        String org = actor.orgId();
        String baseline = baseline(org, requestedBaseline);
        String entityId = params.get("entityId");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> row : selectedMembers(org, baseline, "RELATION")) {
            Map<String, Object> payload = castMap(row.remove("payload"));
            String sourceId = payload.get("sourceId") == null ? String.valueOf(row.get("ownerId")) : String.valueOf(payload.get("sourceId"));
            String targetId = payload.get("targetId") == null ? String.valueOf(row.get("targetId")) : String.valueOf(payload.get("targetId"));
            if (entityId != null && !entityId.isBlank() && !entityId.equals(sourceId) && !entityId.equals(targetId)) continue;
            Map<String, Object> flat = new LinkedHashMap<>();
            flat.put("id", row.get("id"));
            flat.put("version", row.get("version"));
            flat.put("sourceId", sourceId);
            flat.put("targetId", targetId);
            flat.put("sourceName", payload.get("sourceName"));
            flat.put("targetName", payload.get("targetName"));
            flat.put("cardinality", payload.get("cardinality"));
            flat.put("rawCardinality", payload.get("rawCardinality"));
            flat.put("relationKey", payload.get("relationKey"));
            flat.put("relationType", payload.get("relationType"));
            flat.put("sourceRelationId", payload.get("sourceRelationId"));
            flat.put("relationName", payload.get("relationName"));
            flat.put("description", payload.get("description"));
            flat.put("constraintText", payload.get("constraintText"));
            flat.put("ruleText", payload.get("ruleText"));
            flat.put("confirmationState", payload.get("confirmationState"));
            flat.put("sourceOccurrences", payload.get("sourceOccurrences"));
            flat.put("baselineId", baseline);
            rows.add(flat);
        }
        return paginate(filter(rows, params), params);
    }

    Map<String, Object> mappings(CurrentUser actor, String requestedBaseline, Map<String, String> params) {
        String org = actor.orgId();
        String baseline = baseline(org, requestedBaseline);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> row : selectedMembers(org, baseline, "MAPPING")) {
            Map<String, Object> payload = castMap(row.remove("payload"));
            String fromId = payload.get("fromId") == null ? null : String.valueOf(payload.get("fromId"));
            String toId = payload.get("toId") == null ? null : String.valueOf(payload.get("toId"));
            String entityId = params.get("entityId");
            if (entityId != null && !entityId.isBlank() && !entityId.equals(fromId) && !entityId.equals(toId)) continue;
            Map<String, Object> flat = new LinkedHashMap<>();
            flat.put("id", row.get("id"));
            flat.put("version", row.get("version"));
            flat.put("name", row.get("name"));
            flat.put("fromKind", payload.get("fromKind"));
            flat.put("fromId", fromId);
            flat.put("fromName", payload.get("fromName"));
            flat.put("toKind", payload.get("toKind"));
            flat.put("toId", toId);
            flat.put("toName", payload.get("toName"));
            flat.put("mappingType", payload.get("mappingType"));
            flat.put("note", payload.get("note"));
            flat.put("owner", payload.get("owner"));
            flat.put("baselineId", baseline);
            rows.add(flat);
        }
        return paginate(filter(rows, params), params);
    }

    List<Map<String, Object>> occurrences(CurrentUser actor, String assetId, String requestedBaseline) {
        String org = actor.orgId();
        String baseline = baseline(org, requestedBaseline);
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> diagram : selectedMembers(org, baseline, "DIAGRAM")) {
            Map<String, Object> payload = castMap(diagram.get("payload"));
            for (Object rawPage : (List<?>) payload.getOrDefault("pages", List.of())) {
                Map<String, Object> page = castMap(rawPage);
                for (Object rawCard : (List<?>) page.getOrDefault("cards", List.of())) {
                    Map<String, Object> card = castMap(rawCard);
                    if (assetId.equals(String.valueOf(card.get("entityId")))) {
                        Map<String, Object> hit = new LinkedHashMap<>();
                        hit.put("diagramId", diagram.get("id"));
                        hit.put("diagramName", diagram.get("name"));
                        hit.put("diagramVersion", diagram.get("version"));
                        hit.put("topic", payload.get("topic"));
                        hit.put("pageNo", page.get("pageNo"));
                        hit.put("pageName", page.get("name"));
                        hit.put("occurrenceKey", card.get("key"));
                        hit.put("title", card.get("title"));
                        hit.put("baselineId", baseline);
                        hit.put("bbox", card.get("bbox"));
                        result.add(hit);
                    }
                }
            }
        }
        return result;
    }

    Map<String, Object> impact(CurrentUser actor, String kind, String id, String requestedBaseline, String direction, int depth) {
        String org = actor.orgId();
        String baseline = baseline(org, requestedBaseline);
        int maxDepth = Math.max(1, Math.min(depth <= 0 ? 2 : depth, 10));
        boolean both = direction == null || direction.isBlank() || "BOTH".equalsIgnoreCase(direction);
        boolean outbound = both || "OUT".equalsIgnoreCase(direction);
        boolean inbound = both || "IN".equalsIgnoreCase(direction);
        Map<String, List<Map<String, Object>>> graph = new HashMap<>();
        // Existing asset relations in the selected baseline.
        jdbc.query("""
                SELECT r.source_id, r.target_id, r.relation_type, r.relation_key, r.source_relation_id, r.relation_name, r.metadata_json
                FROM eam_baseline_member m
                JOIN eam_relation_version r ON r.org_id = m.org_id AND r.source_id = m.asset_id AND r.source_version = m.version_number
                JOIN eam_baseline_member t ON t.org_id = r.org_id AND t.baseline_id = m.baseline_id AND t.asset_id = r.target_id
                WHERE m.org_id = ? AND m.baseline_id = ?
                """, (RowCallbackHandler) rs -> {
            Map<String, Object> edge = new LinkedHashMap<>();
            edge.put("from", rs.getString("source_id"));
            edge.put("to", rs.getString("target_id"));
            edge.put("type", rs.getString("relation_type"));
            edge.put("label", rs.getString("relation_name") == null ? rs.getString("relation_type") : rs.getString("relation_name"));
            edge.put("relationKey", rs.getString("relation_key"));
            edge.put("sourceRelationId", rs.getString("source_relation_id"));
            edge.put("confirmed", true);
            graph.computeIfAbsent(rs.getString("source_id"), k -> new ArrayList<>()).add(edge);
        }, org, baseline);
        for (Map<String, Object> row : selectedMembers(org, baseline, "RELATION")) {
            Map<String, Object> payload = castMap(row.get("payload"));
            Map<String, Object> edge = new LinkedHashMap<>();
            edge.put("from", String.valueOf(payload.get("sourceId")));
            edge.put("to", String.valueOf(payload.get("targetId")));
            edge.put("type", payload.get("relationType"));
            edge.put("label", payload.get("relationName"));
            edge.put("cardinality", payload.get("cardinality"));
            edge.put("confirmed", "CONFIRMED".equals(payload.get("confirmationState")) || !"UNCONFIRMED".equals(payload.get("confirmationState")));
            String key = "ER:" + row.get("id");
            edge.put("relationKey", key);
            graph.computeIfAbsent(edge.get("from").toString(), k -> new ArrayList<>()).add(edge);
        }
        // Generic MAPPING objects.
        for (Map<String, Object> row : selectedMembers(org, baseline, "MAPPING")) {
            Map<String, Object> payload = castMap(row.get("payload"));
            if (payload.get("fromId") == null || payload.get("toId") == null) continue;
            Map<String, Object> edge = new LinkedHashMap<>();
            edge.put("from", String.valueOf(payload.get("fromId")));
            edge.put("to", String.valueOf(payload.get("toId")));
            edge.put("type", "MAPS_TO");
            edge.put("label", payload.getOrDefault("mappingType", "映射"));
            edge.put("confirmed", true);
            edge.put("relationKey", "MAP:" + row.get("id"));
            graph.computeIfAbsent(edge.get("from").toString(), k -> new ArrayList<>()).add(edge);
        }
        record Node(String id, int depth, String path) {}
        Deque<Node> queue = new ArrayDeque<>();
        queue.add(new Node(id, 0, id));
        Set<String> seen = new HashSet<>();
        List<Map<String, Object>> paths = new ArrayList<>();
        boolean truncated = false;
        while (!queue.isEmpty()) {
            Node current = queue.poll();
            if (current.depth() >= maxDepth) continue;
            for (Map<String, Object> edge : graph.getOrDefault(current.id(), List.of())) {
                String neighbour = String.valueOf(edge.get("to"));
                if (!outbound || neighbour.equals(current.id())) continue;
                if (seen.add(current.path() + ">" + neighbour)) {
                    if (seen.size() > 1000) { truncated = true; break; }
                    Map<String, Object> step = new LinkedHashMap<>();
                    step.put("from", current.id());
                    step.put("to", neighbour);
                    step.put("type", edge.get("type"));
                    step.put("label", edge.get("label"));
                    step.put("cardinality", edge.get("cardinality"));
                    step.put("confirmed", edge.get("confirmed"));
                    step.put("relationKey", edge.get("relationKey"));
                    step.put("depth", current.depth() + 1);
                    step.put("path", current.path() + ">" + neighbour);
                    paths.add(step);
                    queue.add(new Node(neighbour, current.depth() + 1, current.path() + ">" + neighbour));
                }
            }
            if (inbound && !both) {
                for (var entry : graph.entrySet()) {
                    for (Map<String, Object> edge : entry.getValue()) {
                        if (!current.id().equals(String.valueOf(edge.get("to")))) continue;
                        String neighbour = entry.getKey();
                        if (!seen.add(current.path() + "<" + neighbour)) continue;
                        if (seen.size() > 1000) { truncated = true; break; }
                        Map<String, Object> step = new LinkedHashMap<>();
                        step.put("from", neighbour);
                        step.put("to", current.id());
                        step.put("type", edge.get("type"));
                        step.put("label", edge.get("label"));
                        step.put("cardinality", edge.get("cardinality"));
                        step.put("confirmed", edge.get("confirmed"));
                        step.put("depth", current.depth() + 1);
                        step.put("path", current.path() + "<" + neighbour);
                        paths.add(step);
                        queue.add(new Node(neighbour, current.depth() + 1, current.path() + "<" + neighbour));
                    }
                }
            }
            if (truncated) break;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("kind", kind);
        result.put("id", id);
        result.put("baselineId", baseline);
        result.put("depth", maxDepth);
        result.put("paths", paths);
        result.put("truncated", truncated);
        result.put("count", paths.size());
        return result;
    }

    Map<String, byte[]> export(CurrentUser actor, String id, String requestedBaseline, String format) {
        String org = actor.orgId();
        String baseline = baseline(org, requestedBaseline);
        Map<String, Object> diagram = selectedMembers(org, baseline, "DIAGRAM").stream().filter(r -> id.equals(r.get("id"))).findFirst()
                .orElseThrow(() -> error(NOT_FOUND, "当前基线中不存在该 ER 图纸"));
        Map<String, Object> payload = castMap(diagram.get("payload"));
        String fmt = format == null ? "drawio" : format.toLowerCase(Locale.ROOT);
        return switch (fmt) {
            case "drawio", "xml" -> Map.of(id + ".drawio", drawio(payload).getBytes(StandardCharsets.UTF_8));
            case "svg" -> Map.of(id + ".svg", svg(payload).getBytes(StandardCharsets.UTF_8));
            case "png" -> Map.of(id + ".png", png(payload));
            default -> throw error(BAD_REQUEST, "导出格式仅支持 drawio、svg、png");
        };
    }

    private String drawio(Map<String, Object> payload) {
        StringBuilder xml = new StringBuilder();
        xml.append("<mxfile host=\"eam\"><diagram id=\"").append(esc(String.valueOf(payload.getOrDefault("topic", "diagram")))).append("\" name=\"")
                .append(esc(String.valueOf(payload.getOrDefault("title", "实体ER图")))).append("\"><mxGraphModel><root><mxCell id=\"0\"/><mxCell id=\"1\" parent=\"0\"/>");
        int pageIndex = 0;
        for (Object rawPage : (List<?>) payload.getOrDefault("pages", List.of())) {
            pageIndex++;
            Map<String, Object> page = castMap(rawPage);
            int cardIndex = 0;
            Map<String, String> keyToId = new HashMap<>();
            for (Object rawCard : (List<?>) page.getOrDefault("cards", List.of())) {
                Map<String, Object> card = castMap(rawCard);
                String cellId = "c" + pageIndex + "_" + (++cardIndex);
                keyToId.put(String.valueOf(card.get("key")), cellId);
                Map<String, Object> box = castMap(card.get("bbox"));
                boolean core = Boolean.TRUE.equals(card.get("core"));
                xml.append("<mxCell id=\"").append(cellId).append("\" value=\"").append(esc(cardLabel(card))).append("\" style=\"rounded=1;whiteSpace=wrap;html=1;fillColor=")
                        .append(core ? "#fff2cc" : "#dbeef3").append(";strokeColor=#888888;verticalAlign=top;align=left;spacing=8;\" vertex=\"1\" parent=\"1\"><mxGeometry x=\"")
                        .append(number(box.get("x"))).append("\" y=\"").append(number(box.get("y"))).append("\" width=\"")
                        .append(Math.max(180, number(box.get("w")))).append("\" height=\"").append(Math.max(100, number(box.get("h")))).append("\" as=\"geometry\"/></mxCell>");
            }
            for (Object rawEdge : (List<?>) page.getOrDefault("edges", List.of())) {
                Map<String, Object> edge = castMap(rawEdge);
                if (!Boolean.TRUE.equals(edge.get("entityEdge"))) continue;
                String source = keyToId.get(String.valueOf(edge.get("sourceKey"))), target = keyToId.get(String.valueOf(edge.get("targetKey")));
                if (source == null || target == null) continue;
                xml.append("<mxCell id=\"e").append(pageIndex).append("_").append(edge.get("occurrence")).append("\" value=\"")
                        .append(esc(String.valueOf(edge.get("label")))).append("\" style=\"edgeStyle=orthogonalEdgeStyle;rounded=0;html=1;endArrow=ERmany;\" edge=\"1\" parent=\"1\" source=\"")
                        .append(source).append("\" target=\"").append(target).append("\"><mxGeometry relative=\"1\" as=\"geometry\"/></mxCell>");
            }
        }
        xml.append("</root></mxGraphModel></diagram></mxfile>");
        return xml.toString();
    }

    private static String cardLabel(Map<String, Object> card) {
        StringBuilder label = new StringBuilder("<b>").append(escText(String.valueOf(card.get("title")))).append("</b>");
        for (Object raw : (List<?>) card.getOrDefault("fields", List.of())) {
            Map<String, Object> field = castMap(raw);
            label.append("<br>");
            if (Boolean.TRUE.equals(field.get("pk"))) label.append("PK ");
            if (Boolean.TRUE.equals(field.get("fk"))) label.append("FK ");
            label.append(escText(String.valueOf(field.get("name"))));
        }
        return label.toString().replace("\"", "&quot;");
    }

    private String svg(Map<String, Object> payload) {
        Map<String, Object> page = payload.getOrDefault("pages", List.of()) instanceof List<?> pages && !pages.isEmpty() ? castMap(pages.get(0)) : Map.of();
        List<Map<String, Object>> cards = new ArrayList<>();
        for (Object raw : (List<?>) page.getOrDefault("cards", List.of())) cards.add(castMap(raw));
        double minX = cards.stream().mapToDouble(c -> number(castMap(c.get("bbox")).get("x"))).min().orElse(0) - 20;
        double minY = cards.stream().mapToDouble(c -> number(castMap(c.get("bbox")).get("y"))).min().orElse(0) - 20;
        double maxX = cards.stream().mapToDouble(c -> number(castMap(c.get("bbox")).get("x")) + Math.max(180, number(castMap(c.get("bbox")).get("w")))).max().orElse(800) + 20;
        double maxY = cards.stream().mapToDouble(c -> number(castMap(c.get("bbox")).get("y")) + Math.max(100, number(castMap(c.get("bbox")).get("h")))).max().orElse(600) + 20;
        double width = Math.min(1600, Math.max(400, maxX - minX)), height = Math.min(1200, Math.max(300, maxY - minY));
        double scale = Math.min(width / Math.max(1, maxX - minX), height / Math.max(1, maxY - minY));
        StringBuilder svg = new StringBuilder();
        svg.append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 ").append((int) width).append(" ").append((int) height).append("\"><rect width=\"100%\" height=\"100%\" fill=\"#fff\"/>");
        Map<String, Map<String, Object>> byKey = new HashMap<>();
        for (Map<String, Object> card : cards) byKey.put(String.valueOf(card.get("key")), card);
        for (Object raw : (List<?>) page.getOrDefault("edges", List.of())) {
            Map<String, Object> edge = castMap(raw);
            if (!Boolean.TRUE.equals(edge.get("entityEdge"))) continue;
            Map<String, Object> s = byKey.get(String.valueOf(edge.get("sourceKey"))), t = byKey.get(String.valueOf(edge.get("targetKey")));
            if (s == null || t == null) continue;
            Map<String, Object> sb = castMap(s.get("bbox")), tb = castMap(t.get("bbox"));
            double x1 = (number(sb.get("x")) + Math.max(180, number(sb.get("w"))) / 2 - minX) * scale;
            double y1 = (number(sb.get("y")) + Math.max(100, number(sb.get("h"))) / 2 - minY) * scale;
            double x2 = (number(tb.get("x")) + Math.max(180, number(tb.get("w"))) / 2 - minX) * scale;
            double y2 = (number(tb.get("y")) + Math.max(100, number(tb.get("h"))) / 2 - minY) * scale;
            svg.append("<line x1=\"").append(x1).append("\" y1=\"").append(y1).append("\" x2=\"").append(x2).append("\" y2=\"").append(y2).append("\" stroke=\"#8b6f66\" stroke-width=\"1.4\"/>");
        }
        int count = 0;
        for (Map<String, Object> card : cards) {
            if (++count > 800) break;
            Map<String, Object> box = castMap(card.get("bbox"));
            double x = (number(box.get("x")) - minX) * scale, y = (number(box.get("y")) - minY) * scale;
            double w = Math.max(180, number(box.get("w"))) * scale, h = Math.max(100, number(box.get("h"))) * scale;
            svg.append("<rect x=\"").append(x).append("\" y=\"").append(y).append("\" width=\"").append(w).append("\" height=\"").append(h)
                    .append("\" rx=\"8\" fill=\"").append(Boolean.TRUE.equals(card.get("core")) ? "#fff2cc" : "#dbeef3").append("\" stroke=\"#888\"/>");
            svg.append("<text x=\"").append(x + 8).append("\" y=\"").append(y + 20).append("\" font-size=\"12\" font-family=\"sans-serif\" font-weight=\"bold\">")
                    .append(escText(String.valueOf(card.get("title")))).append("</text>");
            int line = 0;
            for (Object rawField : (List<?>) card.getOrDefault("fields", List.of())) {
                if (++line > 12) break;
                Map<String, Object> field = castMap(rawField);
                String text = (Boolean.TRUE.equals(field.get("pk")) ? "PK " : "") + (Boolean.TRUE.equals(field.get("fk")) ? "FK " : "") + field.get("name");
                svg.append("<text x=\"").append(x + 8).append("\" y=\"").append(y + 38 + line * 15).append("\" font-size=\"10\" font-family=\"sans-serif\">")
                        .append(escText(text)).append("</text>");
            }
        }
        svg.append("</svg>");
        return svg.toString();
    }

    private byte[] png(Map<String, Object> payload) {
        try {
            BufferedImage image = new BufferedImage(1200, 800, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = image.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(Color.WHITE); g.fillRect(0, 0, 1200, 800);
            g.setColor(Color.DARK_GRAY); g.setFont(new Font("SansSerif", Font.BOLD, 20));
            g.drawString(String.valueOf(payload.getOrDefault("title", "ER Diagram")), 24, 32);
            Map<String, Object> page = payload.getOrDefault("pages", List.of()) instanceof List<?> pages && !pages.isEmpty() ? castMap(pages.get(0)) : Map.of();
            List<Map<String, Object>> cards = new ArrayList<>();
            for (Object raw : (List<?>) page.getOrDefault("cards", List.of())) cards.add(castMap(raw));
            double maxX = Math.max(1, cards.stream().mapToDouble(c -> number(castMap(c.get("bbox")).get("x")) + 240).max().orElse(1));
            double maxY = Math.max(1, cards.stream().mapToDouble(c -> number(castMap(c.get("bbox")).get("y")) + 160).max().orElse(1));
            int index = 0;
            int cols = 6;
            for (Map<String, Object> card : cards) {
                if (index >= 120) break;
                int x = 20 + (index % cols) * 190, y = 55 + (index / cols) * 120;
                if (y > 730) break;
                g.setColor(Boolean.TRUE.equals(card.get("core")) ? new Color(255, 242, 204) : new Color(219, 238, 243));
                g.fillRoundRect(x, y, 175, 100, 10, 10);
                g.setColor(new Color(120, 120, 120)); g.drawRoundRect(x, y, 175, 100, 10, 10);
                g.setColor(Color.BLACK); g.setFont(new Font("SansSerif", Font.BOLD, 11));
                g.drawString(clip(String.valueOf(card.get("title")), 22), x + 8, y + 18);
                g.setFont(new Font("SansSerif", Font.PLAIN, 10));
                int line = 0;
                for (Object rawField : (List<?>) card.getOrDefault("fields", List.of())) {
                    if (++line > 6) break;
                    Map<String, Object> field = castMap(rawField);
                    g.drawString(clip((Boolean.TRUE.equals(field.get("pk")) ? "PK " : "") + (Boolean.TRUE.equals(field.get("fk")) ? "FK " : "") + field.get("name"), 24), x + 8, y + 32 + line * 11);
                }
                index++;
            }
            g.dispose();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String clip(String value, int max) {
        return value == null ? "" : value.length() > max ? value.substring(0, max) + "…" : value;
    }

    private static String esc(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String escText(String value) {
        return esc(value == null ? "" : value);
    }

    // Generic helpers.
    private static Map<String, Object> paginate(List<Map<String, Object>> rows, Map<String, String> params) {
        int page = Math.max(1, parseInt(params.get("page"), 1));
        int pageSize = Math.max(1, Math.min(200, parseInt(params.get("pageSize"), parseInt(params.get("size"), 50))));
        int from = Math.min((page - 1) * pageSize, rows.size());
        int to = Math.min(from + pageSize, rows.size());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", new ArrayList<>(rows.subList(from, to)));
        result.put("total", rows.size());
        result.put("page", page);
        result.put("pageSize", pageSize);
        return result;
    }

    private static List<Map<String, Object>> filter(List<Map<String, Object>> rows, Map<String, String> params) {
        String keyword = params.getOrDefault("keyword", params.getOrDefault("search", "")).trim().toLowerCase(Locale.ROOT);
        String kind = params.get("kind");
        String state = params.get("state");
        if (keyword.isBlank() && (kind == null || kind.isBlank()) && (state == null || state.isBlank())) return rows;
        return rows.stream().filter(row -> {
            if (kind != null && !kind.isBlank() && !kind.equals(String.valueOf(row.get("kind")))) return false;
            if (state != null && !state.isBlank() && !state.equals(String.valueOf(row.get("state")))) return false;
            if (keyword.isBlank()) return true;
            return row.values().stream().anyMatch(value -> String.valueOf(value).toLowerCase(Locale.ROOT).contains(keyword));
        }).toList();
    }

    private static int parseInt(String value, int fallback) {
        try { return value == null || value.isBlank() ? fallback : Integer.parseInt(value.trim()); }
        catch (NumberFormatException ex) { return fallback; }
    }

    private static int number(Object value) {
        return value instanceof Number n ? n.intValue() : 0;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : new LinkedHashMap<>();
    }
}
