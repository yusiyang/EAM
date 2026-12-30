package com.eam.core;

import static com.eam.core.CoreData.error;

import com.eam.core.CoreData.Relation;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class RelationTypes {
    record Type(String code, String name, String category, boolean directed, String inverseCode,
                List<String> sourceTypes, List<String> targetTypes, String impactMode, int defaultStrength,
                int sortNo, String color, String dashStyle, boolean active, String description) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    RelationTypes(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    List<Type> catalog() {
        return jdbc.query("""
                SELECT code, name, category, directed, inverse_code, source_types_json, target_types_json,
                    impact_mode, default_strength, sort_no, color, dash_style, active, description
                FROM eam_relation_type ORDER BY sort_no, code
                """, this::typeRow);
    }

    Map<String, Type> byCode(boolean activeOnly) {
        Map<String, Type> result = new LinkedHashMap<>();
        for (Type type : catalog()) {
            if (!activeOnly || type.active()) result.put(type.code(), type);
        }
        return result;
    }

    Type require(String code, boolean activeOnly) {
        String normalized = normalize(code);
        Type type = byCode(activeOnly).get(normalized);
        if (type == null) {
            throw error(HttpStatus.UNPROCESSABLE_ENTITY, "未注册的关系类型：" + normalized);
        }
        return type;
    }

    Type lookup(String code) {
        String normalized = normalize(code);
        Type type = byCode(false).get(normalized);
        if (type != null) return type;
        return new Type(normalized, normalized, "OTHER", true, null, List.of(), List.of(), "NONE", 3, 900,
                "#94a3b8", "2 3", true, null);
    }

    Map<String, String> impactModes() {
        Map<String, String> result = new HashMap<>();
        for (Type type : catalog()) {
            if (type.active()) result.put(type.code(), normalizeImpact(type.impactMode()));
        }
        return result;
    }

    void validateAll(String org, String baseline, String sourceId, String sourceType, List<Relation> relations,
                     Set<String> baseKeys) {
        if (relations == null || relations.isEmpty()) return;
        Map<String, Type> types = byCode(true);
        Map<String, String> targetTypes = targetTypes(org, relations);
        for (Relation relation : relations) {
            String code = normalize(relation.type());
            Type type = types.get(code);
            if (type == null) {
                throw error(HttpStatus.UNPROCESSABLE_ENTITY, "未注册或已停用的关系类型：" + code);
            }
            String targetType = targetTypes.get(relation.targetId());
            if (targetType == null) {
                throw error(HttpStatus.UNPROCESSABLE_ENTITY, "关系目标不在当前基线：" + relation.targetId());
            }
            if (!allowed(type.sourceTypes(), sourceType) || !allowed(type.targetTypes(), targetType)) {
                throw error(HttpStatus.UNPROCESSABLE_ENTITY,
                        "关系类型 " + code + " 不允许连接 " + sourceType + " → " + targetType);
            }
            String identity = identity(relation);
            if (baseKeys != null && baseKeys.contains(identity)) continue;
            String inverseCode = type.inverseCode() == null || type.inverseCode().isBlank()
                    ? (!type.directed() ? code : null) : normalize(type.inverseCode());
            if (inverseCode == null) continue;
            if (inverseExists(org, baseline, relation.targetId(), sourceId, inverseCode)) {
                throw error(HttpStatus.UNPROCESSABLE_ENTITY,
                        "已存在反向关系 " + inverseCode + "，不能重复添加 " + code);
            }
        }
    }

    private Map<String, String> targetTypes(String org, List<Relation> relations) {
        Set<String> ids = new HashSet<>();
        for (Relation relation : relations) if (relation != null && relation.targetId() != null) ids.add(relation.targetId());
        if (ids.isEmpty()) return Map.of();
        String marks = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(org);
        args.addAll(ids);
        Map<String, String> result = new HashMap<>();
        jdbc.query("SELECT id, asset_type FROM eam_asset WHERE org_id = ? AND id IN (" + marks + ")",
                rs -> { result.put(rs.getString(1), rs.getString(2)); }, args.toArray());
        return result;
    }

    private boolean inverseExists(String org, String baseline, String sourceId, String targetId, String type) {
        if (baseline == null || baseline.isBlank()) return false;
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM eam_relation_version r
                    JOIN eam_baseline_member m ON m.org_id = r.org_id AND m.baseline_id = ?
                        AND m.asset_id = r.source_id AND m.version_number = r.source_version
                    WHERE r.org_id = ? AND r.source_id = ? AND r.target_id = ?
                        AND UPPER(r.relation_type) = ?
                )
                """, Boolean.class, baseline, org, sourceId, targetId, normalize(type)));
    }

    static String identity(Relation relation) {
        return normalize(relation.type()) + "|" + relation.targetId() + "|" + relationKey(relation);
    }

    static String relationKey(Relation relation) {
        String key = relation.relationKey();
        return key == null || key.isBlank() ? normalize(relation.type()).toLowerCase(Locale.ROOT) : key.strip();
    }

    static String normalize(String value) {
        return value == null ? "" : value.strip().toUpperCase(Locale.ROOT);
    }

    static String normalizeImpact(String value) {
        String mode = value == null ? "NONE" : value.strip().toUpperCase(Locale.ROOT);
        return Set.of("NONE", "FORWARD", "REVERSE", "BOTH").contains(mode) ? mode : "NONE";
    }

    private static boolean allowed(List<String> types, String actual) {
        return types == null || types.isEmpty() || types.contains(actual);
    }

    private Type typeRow(ResultSet rs, int row) throws SQLException {
        return new Type(rs.getString("code"), rs.getString("name"), rs.getString("category"),
                rs.getBoolean("directed"), rs.getString("inverse_code"),
                stringList(rs.getString("source_types_json")), stringList(rs.getString("target_types_json")),
                normalizeImpact(rs.getString("impact_mode")), rs.getInt("default_strength"),
                rs.getInt("sort_no"), rs.getString("color"), rs.getString("dash_style"),
                rs.getBoolean("active"), rs.getString("description"));
    }

    private List<String> stringList(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        try {
            List<String> values = json.readValue(raw, new TypeReference<>() {});
            return values == null ? List.of() : List.copyOf(values);
        } catch (Exception failure) {
            throw new IllegalStateException("Invalid relation type list", failure);
        }
    }
}
