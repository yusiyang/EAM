package com.eam.core;

import static com.eam.core.CoreData.error;
import static com.eam.core.CoreData.resourceId;

import com.eam.core.CoreData.Asset;
import com.eam.core.CoreData.Relation;
import com.eam.core.Modeling.Draft;
import com.eam.security.Access;
import com.eam.security.Access.CurrentUser;
import com.fasterxml.jackson.databind.JsonNode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class RelationService {
    private final CoreData data;
    private final Modeling modeling;
    private final RelationTypes types;

    RelationService(CoreData data, Modeling modeling, RelationTypes types) {
        this.data = data;
        this.modeling = modeling;
        this.types = types;
    }

    record RelationItem(String id, String sourceId, String sourceCode, String sourceName, String sourceType,
                        String targetId, String targetCode, String targetName, String targetType,
                        String type, String typeName, String category, boolean directed, String impactMode,
                        String relationKey, String sourceRelationId, String name, String rawType,
                        JsonNode metadata, String direction) {}

    record RelationQuery(List<RelationItem> items, int total, int page, int pageSize, String baselineId) {}

    record Candidate(String id, String code, String name, String type, String domain, String status, int version) {}

    record ChangeRequest(String operation, String sourceId, String targetId, String type, String relationKey,
                         String sourceRelationId, String name, String rawType, String metadataJson,
                         String previousTargetId, String previousType, String previousRelationKey) {}

    record ChangeResult(String draftId, int revision, boolean created, String sourceAssetId, String action) {}

    RelationQuery query(CurrentUser actor, String assetId, String baselineId, String direction,
                        String typeCode, Integer page, Integer pageSize) {
        String org = actor.orgId();
        String baseline = baselineId == null || baselineId.isBlank()
                ? data.baseline(org, false) : resourceId(baselineId, "baselineId");
        int p = Math.max(1, page == null ? 1 : page);
        int size = Math.max(1, Math.min(200, pageSize == null ? 100 : pageSize));
        if (baseline == null) return new RelationQuery(List.of(), 0, p, size, null);
        String asset = assetId == null || assetId.isBlank() ? null : resourceId(assetId, "assetId");
        String dir = direction == null || direction.isBlank() ? "BOTH" : direction.strip().toUpperCase(Locale.ROOT);
        if (!Set.of("BOTH", "IN", "OUT").contains(dir)) {
            throw error(HttpStatus.BAD_REQUEST, "direction 仅支持 BOTH、IN、OUT");
        }
        StringBuilder where = new StringBuilder("""
                WHERE r.org_id = ?
                """);
        List<Object> args = new ArrayList<>(List.of(org));
        if (asset != null) {
            if ("OUT".equals(dir)) {
                where.append(" AND r.source_id = ?");
                args.add(asset);
            } else if ("IN".equals(dir)) {
                where.append(" AND r.target_id = ?");
                args.add(asset);
            } else {
                where.append(" AND (r.source_id = ? OR r.target_id = ?)");
                args.add(asset);
                args.add(asset);
            }
        }
        if (typeCode != null && !typeCode.isBlank()) {
            where.append(" AND UPPER(r.relation_type) = ?");
            args.add(RelationTypes.normalize(typeCode));
        }
        String from = """
                FROM eam_relation_version r
                JOIN eam_baseline_member sm ON sm.org_id = r.org_id AND sm.baseline_id = ?
                    AND sm.asset_id = r.source_id AND sm.version_number = r.source_version
                JOIN eam_asset sa ON sa.org_id = r.org_id AND sa.id = r.source_id
                JOIN eam_asset_version sv ON sv.org_id = r.org_id AND sv.asset_id = r.source_id
                    AND sv.version_number = r.source_version
                JOIN eam_baseline_member tm ON tm.org_id = r.org_id AND tm.baseline_id = ?
                    AND tm.asset_id = r.target_id
                JOIN eam_asset ta ON ta.org_id = r.org_id AND ta.id = r.target_id
                JOIN eam_asset_version tv ON tv.org_id = r.org_id AND tv.asset_id = r.target_id
                    AND tv.version_number = tm.version_number
                """;
        List<Object> countArgs = new ArrayList<>();
        countArgs.add(baseline);
        countArgs.add(baseline);
        countArgs.addAll(args);
        Integer total = data.jdbc.queryForObject("SELECT COUNT(*) " + from + where, Integer.class, countArgs.toArray());
        List<Object> pageArgs = new ArrayList<>(countArgs);
        pageArgs.add(size);
        pageArgs.add((long) (p - 1) * size);
        List<RelationItem> items = data.jdbc.query("""
                SELECT r.id, r.source_id, sa.code AS source_code, sv.asset_name AS source_name, sa.asset_type AS source_type,
                    r.target_id, ta.code AS target_code, tv.asset_name AS target_name, ta.asset_type AS target_type,
                    r.relation_type, r.relation_key, r.source_relation_id, r.relation_name, r.raw_type, r.metadata_json
                """ + from + where + """
                ORDER BY r.source_id, r.relation_type, r.target_id, r.id
                LIMIT ? OFFSET ?
                """, (rs, row) -> item(rs, asset), pageArgs.toArray());
        return new RelationQuery(items, total == null ? 0 : total, p, size, baseline);
    }

    List<Candidate> candidates(CurrentUser actor, String sourceId, String side, String typeCode,
                               String keyword, Integer limit) {
        if (sourceId == null || sourceId.isBlank()) throw error(HttpStatus.BAD_REQUEST, "缺少当前资产");
        if (typeCode == null || typeCode.isBlank()) throw error(HttpStatus.BAD_REQUEST, "缺少关系类型");
        String org = actor.orgId();
        String baseline = data.baseline(org, false);
        modeling.requireBaselineAsset(org, baseline, resourceId(sourceId, "sourceId"));
        RelationTypes.Type type = types.require(typeCode, true);
        String currentType = data.currentAsset(org, resourceId(sourceId, "sourceId")).type();
        String requestedSide = side == null || side.isBlank() ? "TARGET" : side.strip().toUpperCase(Locale.ROOT);
        if (!Set.of("SOURCE", "TARGET").contains(requestedSide)) {
            throw error(HttpStatus.BAD_REQUEST, "side 仅支持 SOURCE 或 TARGET");
        }
        List<String> allowedTypes = "SOURCE".equals(requestedSide) ? type.sourceTypes() : type.targetTypes();
        if ("TARGET".equals(requestedSide) && !typesAllowed(type.sourceTypes(), currentType)) {
            throw error(HttpStatus.UNPROCESSABLE_ENTITY, "当前资产类型不适用于关系 " + type.code());
        }
        if ("SOURCE".equals(requestedSide) && !typesAllowed(type.targetTypes(), currentType)) {
            throw error(HttpStatus.UNPROCESSABLE_ENTITY, "当前资产类型不适用于关系 " + type.code());
        }
        int max = Math.max(1, Math.min(200, limit == null ? 60 : limit));
        StringBuilder sql = new StringBuilder("""
                SELECT a.id, a.code, v.asset_name, a.asset_type, a.domain, v.status, v.version_number
                FROM eam_baseline_member m
                JOIN eam_asset a ON a.org_id = m.org_id AND a.id = m.asset_id
                JOIN eam_asset_version v ON v.org_id = m.org_id AND v.asset_id = m.asset_id
                    AND v.version_number = m.version_number
                WHERE m.org_id = ? AND m.baseline_id = ? AND a.id <> ?
                """);
        List<Object> args = new ArrayList<>(List.of(org, baseline, sourceId));
        if (!allowedTypes.isEmpty()) {
            sql.append(" AND a.asset_type IN (")
                    .append(String.join(",", java.util.Collections.nCopies(allowedTypes.size(), "?")))
                    .append(")");
            args.addAll(allowedTypes);
        }
        String needle = keyword == null ? "" : keyword.strip().toLowerCase(Locale.ROOT);
        if (!needle.isEmpty()) {
            sql.append(" AND (LOWER(v.asset_name) LIKE ? OR LOWER(a.code) LIKE ?)");
            String like = "%" + needle + "%";
            args.add(like);
            args.add(like);
        }
        sql.append(" ORDER BY a.asset_type, a.code, a.id LIMIT ?");
        args.add(max);
        return data.jdbc.query(sql.toString(), (rs, row) -> new Candidate(rs.getString(1), rs.getString(2),
                rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getInt(7)), args.toArray());
    }

    @Transactional
    ChangeResult change(CurrentUser actor, ChangeRequest request) {
        Access.require("ADMIN", "DESIGNER");
        if (request == null || request.operation() == null) throw error(HttpStatus.BAD_REQUEST, "缺少关系操作");
        String operation = request.operation().strip().toUpperCase(Locale.ROOT);
        if (!Set.of("ADD", "UPDATE", "REMOVE").contains(operation)) {
            throw error(HttpStatus.BAD_REQUEST, "operation 仅支持 ADD、UPDATE、REMOVE");
        }
        String org = actor.orgId();
        String sourceId = resourceId(request.sourceId(), "sourceId");
        String baseline = data.baseline(org, true);
        modeling.requireBaselineAsset(org, baseline, sourceId);
        Modeling.WorkingDraft working = modeling.workingDraft(actor, sourceId);
        Draft draft = working.draft();
        List<Relation> current = new ArrayList<>(draft.relations());
        String previousTarget = optionalId(request.previousTargetId(), "previousTargetId");
        String previousType = optionalType(request.previousType(), "previousType");
        String previousKey = optionalText(request.previousRelationKey(), "previousRelationKey", 120);
        if (previousKey == null && previousType != null) previousKey = previousType.toLowerCase(Locale.ROOT);
        if ("REMOVE".equals(operation) || "UPDATE".equals(operation)) {
            if (previousTarget == null || previousType == null || previousKey == null) {
                throw error(HttpStatus.BAD_REQUEST, "更新或删除关系时必须提供原关系");
            }
            String query = request.type() == null ? null : RelationTypes.normalize(request.type());
            if ("REMOVE".equals(operation) && query != null && !query.equals(previousType)) {
                throw error(HttpStatus.BAD_REQUEST, "原关系类型不一致");
            }
        }
        Relation previous = null;
        if (previousTarget != null && previousType != null && previousKey != null) {
            previous = find(current, previousTarget, previousType, previousKey);
            if (previous == null) throw error(HttpStatus.CONFLICT, "关系中不存在对应的源关系，请刷新后重试");
        }
        String targetId = null;
        String typeCode = null;
        if (!"REMOVE".equals(operation)) {
            targetId = resourceId(request.targetId(), "targetId");
            typeCode = optionalType(request.type(), "type");
            if (typeCode == null) throw error(HttpStatus.BAD_REQUEST, "缺少关系类型");
            if (!targetId.equals(sourceId)) modeling.requireBaselineAsset(org, baseline, targetId);
        }
        if ("REMOVE".equals(operation)) {
            current.remove(previous);
        } else {
            String key = optionalText(request.relationKey(), "relationKey", 120);
            if (key == null) key = typeCode.toLowerCase(Locale.ROOT);
            String sourceRelationId = optionalText(request.sourceRelationId(), "sourceRelationId", 120);
            String rawType = optionalText(request.rawType(), "rawType", 200);
            if (sourceRelationId == null && previous != null) sourceRelationId = previous.sourceRelationId();
            if (rawType == null && previous != null) rawType = previous.rawType();
            String name = optionalText(request.name(), "name", 400);
            String metadata = optionalText(request.metadataJson(), "metadataJson", 20000);
            if (metadata != null) {
                try {
                    if (!data.node(metadata).isObject()) throw new IllegalArgumentException();
                } catch (Exception bad) {
                    throw error(HttpStatus.BAD_REQUEST, "metadataJson 必须为 JSON 对象");
                }
            }
            Relation replacement = new Relation(targetId, typeCode, key, sourceRelationId, name, rawType, metadata);
            if ("UPDATE".equals(operation)) current.remove(previous);
            if (current.stream().anyMatch(item -> RelationTypes.identity(item).equals(RelationTypes.identity(replacement)))) {
                throw error(HttpStatus.CONFLICT, "相同来源、目标、类型和关系键的关系已存在");
            }
            current.add(replacement);
        }
        List<Modeling.EditRelation> edits = current.stream()
                .map(item -> new Modeling.EditRelation(null, item.targetId(), item.type(), item.relationKey(),
                        item.sourceRelationId(), item.name(), item.rawType(), item.metadataJson()))
                .toList();
        Draft updated = modeling.edit(actor, draft.id(), new Modeling.EditDraft(draft.revision(), null, null, edits, false));
        Map<String, Object> audit = new HashMap<>();
        audit.put("operation", operation);
        audit.put("sourceId", sourceId);
        if (targetId != null) audit.put("targetId", targetId);
        if (typeCode != null) audit.put("type", typeCode);
        if (previousType != null) audit.put("previousType", previousType);
        data.audit(actor, "RELATION_CHANGE_APPLIED", "DRAFT", draft.id(), audit);
        return new ChangeResult(updated.id(), updated.revision(), working.created(), sourceId, operation);
    }

    private RelationItem item(ResultSet rs, String currentAsset) throws SQLException {
        String typeCode = rs.getString("relation_type");
        RelationTypes.Type type = types.lookup(typeCode);
        boolean outgoing = currentAsset != null && currentAsset.equals(rs.getString("source_id"));
        return new RelationItem(rs.getString("id"), rs.getString("source_id"), rs.getString("source_code"),
                rs.getString("source_name"), rs.getString("source_type"), rs.getString("target_id"),
                rs.getString("target_code"), rs.getString("target_name"), rs.getString("target_type"),
                typeCode, type.name(), type.category(), type.directed(), type.impactMode(),
                rs.getString("relation_key"), rs.getString("source_relation_id"), rs.getString("relation_name"),
                rs.getString("raw_type"), data.node(rs.getString("metadata_json")),
                currentAsset == null ? null : outgoing ? "OUT" : "IN");
    }

    private static boolean typesAllowed(List<String> allowed, String actual) {
        return allowed == null || allowed.isEmpty() || allowed.contains(actual);
    }

    private static Relation find(List<Relation> relations, String targetId, String typeCode, String key) {
        for (Relation relation : relations) {
            if (relation.targetId().equals(targetId)
                    && RelationTypes.normalize(relation.type()).equals(typeCode)
                    && RelationTypes.relationKey(relation).equals(key)) return relation;
        }
        return null;
    }

    private static String optionalId(String value, String field) {
        if (value == null || value.isBlank()) return null;
        return resourceId(value, field);
    }

    private static String optionalType(String value, String field) {
        if (value == null || value.isBlank()) return null;
        return optionalText(value, field, 80).toUpperCase(Locale.ROOT);
    }

    private static String optionalText(String value, String field, int max) {
        if (value == null || value.isBlank()) return null;
        if (value.length() > max) throw error(HttpStatus.BAD_REQUEST, field + " 不得超过 " + max + " 个字符");
        return value.strip();
    }
}
