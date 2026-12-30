package com.eam.core;

import com.eam.security.Access.CurrentUser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class CoreData {
    static final List<String> DOMAINS = List.of("BUSINESS", "APPLICATION", "DATA", "TECHNOLOGY", "INTEGRATION");
    final JdbcTemplate jdbc;
    final ObjectMapper json;

    CoreData(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    record Asset(String id, String code, String name, String domain, String type, String status,
                 int version, String orgId, JsonNode attributes, OffsetDateTime updatedAt) {}
    record Edge(String id, String sourceId, String targetId, String type, String relationKey, String relationName) {
        Edge(String id, String sourceId, String targetId, String type) {
            this(id, sourceId, targetId, type, null, null);
        }
    }
    record Relation(String targetId, String type, String relationKey, String sourceRelationId, String name,
                    String rawType, String metadataJson) {
        Relation(String targetId, String type) {
            this(targetId, type, type == null ? null : type.toLowerCase(Locale.ROOT), null, null, null, null);
        }

        Relation withKey(String key, String sourceRelationId, String name, String rawType, String metadataJson) {
            return new Relation(targetId, type, key, sourceRelationId, name, rawType, metadataJson);
        }
    }
    record Graph(List<Asset> nodes, List<Edge> edges) {}
    record Version(Asset asset, List<Relation> relations) {}
    record VersionSummary(int version, String name, String status, OffsetDateTime createdAt) {}
    record Audit(String id, String action, String entityType, String entityId, String actor, String actorId,
                 OffsetDateTime createdAt, JsonNode details) {}

    List<Asset> assets(String org, String baseline, String domain) {
        return assets(org, baseline, domain, "");
    }

    List<Asset> assets(String org, String baseline, String domain, String view) {
        boolean labelsOnly = Set.of("labels", "compare", "templates", "scenarios").contains(view);
        return jdbc.query("""
                SELECT a.id, a.org_id, a.code, a.domain, a.asset_type, v.asset_name, v.status, v.version_number,
                    CASE WHEN ? THEN NULL ELSE v.attributes_json END AS attributes_json, v.created_at
                FROM eam_baseline_member m
                JOIN eam_asset a ON a.org_id = m.org_id AND a.id = m.asset_id
                JOIN eam_asset_version v ON v.org_id = m.org_id AND v.asset_id = m.asset_id
                    AND v.version_number = m.version_number
                WHERE m.org_id = ? AND m.baseline_id = ? AND (? = '' OR a.domain = ?)
                    AND (NOT ? OR a.asset_type = 'PROCESS')
                ORDER BY a.domain, a.code, a.id
                """, (rs, row) -> assetRow(rs, view), labelsOnly, org, baseline, domain, domain,
                "compare".equals(view) || "processDetails".equals(view));
    }

    /** 只读取指定类型的资产，避免按类型筛选时把整个业务域都装载、序列化一遍。 */
    List<Asset> assetsOfTypes(String org, String baseline, Collection<String> types, String view) {
        if (types.isEmpty()) return List.of();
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
                (rs, row) -> assetRow(rs, view), args.toArray());
    }

    Asset currentAsset(String org, String assetId) {
        return one(jdbc.query("""
                SELECT a.id, a.org_id, a.code, a.domain, a.asset_type, v.asset_name, v.status, v.version_number, v.attributes_json, v.created_at
                FROM eam_asset a JOIN eam_asset_version v ON v.org_id = a.org_id AND v.asset_id = a.id
                    AND v.version_number = a.current_version
                WHERE a.org_id = ? AND a.id = ?
                """, this::assetRow, org, assetId), "Asset");
    }

    List<VersionSummary> versions(String org, String assetId) {
        return jdbc.query("""
                SELECT version_number, asset_name, status, created_at
                FROM eam_asset_version WHERE org_id = ? AND asset_id = ?
                ORDER BY version_number DESC
                """, (rs, row) -> new VersionSummary(rs.getInt(1), rs.getString(2), rs.getString(3),
                rs.getObject(4, OffsetDateTime.class)), org, assetId);
    }

    Version version(String org, String assetId, int number) {
        Asset asset = one(jdbc.query("""
                SELECT a.id, a.org_id, a.code, a.domain, a.asset_type, v.asset_name, v.status, v.version_number, v.attributes_json, v.created_at
                FROM eam_asset a JOIN eam_asset_version v ON v.org_id = a.org_id AND v.asset_id = a.id
                WHERE a.org_id = ? AND a.id = ? AND v.version_number = ?
                """, this::assetRow, org, assetId, number), "Asset version");
        return new Version(asset, relations(org, assetId, number));
    }

    private Asset assetRow(ResultSet rs, int row) throws SQLException {
        return assetRow(rs, "");
    }

    private Asset assetRow(ResultSet rs, String view) throws SQLException {
        String type = rs.getString("asset_type");
        return new Asset(rs.getString("id"), rs.getString("code"), rs.getString("asset_name"), rs.getString("domain"),
                type, rs.getString("status"), rs.getInt("version_number"), rs.getString("org_id"),
                attributes(rs.getString("attributes_json"), type, view), rs.getObject("created_at", OffsetDateTime.class));
    }

    private static final Set<String> SUMMARY = Set.of("ownerDepartment", "department", "complianceStatus", "合规状态",
            "businessDomain", "所属业务域", "业务域", "systemType", "应用系统类型", "系统类型", "region", "所属区域", "区域",
            "branchName", "分支机构", "所属机构");
    private static final Set<String> DIRECTORY = Set.of("level", "topic", "sourceCode", "streamCode", "orderNo",
            "parentCode", "parentName", "domainName", "domainCode", "businessDomain", "businessRole", "processKind",
            "purpose", "definition", "scope", "capability", "capabilities", "inputEntities", "outputEntities",
            "customers", "channels", "partners");
    private static final Set<String> LINKS = Set.of("parentCode", "marketClass", "domainName", "domainCode",
            "businessDomain", "capability", "capabilities", "inputEntities", "outputEntities", "customers", "channels", "partners");
    private static final Set<String> PROCESS_INDEX = Set.of("owner", "tags", "category", "level", "parentCode", "boundary",
            "vendor", "location", "businessDomain", "所属业务域", "业务域", "prohibited", "banReason", "complianceLevel");
    private static final Set<String> CRUD_PROCESS = Set.of("level", "processKind", "orderNo", "businessRole",
            "operationMode", "parentCode", "parentName", "domainName", "domainCode", "businessDomain", "flowName",
            "topic", "entityCrud", "valueStreamCode", "valueStreamName", "sourceCode");

    JsonNode attributes(String raw, String type, String view) {
        if (raw == null) return json.createObjectNode();
        Set<String> keys = switch (view) {
            case "issues", "summary" -> SUMMARY;
            case "index" -> "PROCESS".equals(type) ? PROCESS_INDEX : null;
            case "process" -> "PROCESS".equals(type) ? DIRECTORY : "DOMAIN".equals(type) ? null : LINKS;
            case "object" -> "BUSINESS_OBJECT".equals(type) ? null : OBJECT_REFS;
            case "objectSummary" -> "BUSINESS_OBJECT".equals(type) ? Set.of("subject") : Set.of();
            case "entitySummary" -> "ENTITY".equals(type) ? Set.of("businessObject", "isCore", "purpose", "description",
                    "implementationMode", "sourceAction", "source") : Set.of();
            case "crud" -> "PROCESS".equals(type) ? CRUD_PROCESS
                    : "ENTITY".equals(type) ? Set.of("businessObject", "isCore") : Set.of();
            case "domain", "entity", "capability", "market", "product" -> PRIMARY.get(view).contains(type) ? null : LINKS;
            default -> null;
        };
        if (keys == null) {
            var values = node(raw);
            if ("maturity".equals(view) && "PROCESS".equals(type) && values instanceof com.fasterxml.jackson.databind.node.ObjectNode fields) {
                var flow = fields.remove("flow");
                fields.put("hasDiagram", flow != null && flow.path("nodes").isArray() && !flow.path("nodes").isEmpty()
                        && flow.path("edges").isArray() && !flow.path("edges").isEmpty());
            }
            return values;
        }
        var result = json.createObjectNode();
        // 跳过未选中的嵌套图形，避免为每个流程构造完整的 JSON 树。
        try (var parser = json.getFactory().createParser(raw)) {
            if (parser.nextToken() != com.fasterxml.jackson.core.JsonToken.START_OBJECT) return result;
            while (parser.nextFieldName() != null) {
                String key = parser.currentName();
                parser.nextToken();
                if (keys.contains(key)) result.set(key, json.readTree(parser));
                else {
                    if (keys == DIRECTORY && "flow".equals(key) && parser.isExpectedStartObjectToken()) result.put("hasDiagram", true);
                    parser.skipChildren();
                }
            }
            return result;
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Invalid stored attributes", e);
        }
    }

    List<Relation> relations(String org, String source, int version) {
        return jdbc.query("""
                SELECT target_id, relation_type, relation_key, source_relation_id, relation_name, raw_type, metadata_json
                FROM eam_relation_version
                WHERE org_id = ? AND source_id = ? AND source_version = ? ORDER BY target_id, relation_type, relation_key, id
                """, (rs, row) -> new Relation(rs.getString("target_id"), rs.getString("relation_type"),
                rs.getString("relation_key"), rs.getString("source_relation_id"), rs.getString("relation_name"),
                rs.getString("raw_type"), rs.getString("metadata_json")), org, source, version);
    }

    Graph graph(String org, String baseline) {
        return graph(org, baseline, "", false);
    }

    Graph graph(String org, String baseline, String businessView, boolean compact) {
        boolean business = !businessView.isBlank();
        String projection = compact ? (business ? businessView : "index") : "";
        var nodes = assets(org, baseline, business ? "BUSINESS" : "", projection);
        if (compact && Set.of("compare", "processDetails", "templates", "scenarios", "issues").contains(businessView)) {
            return new Graph(nodes, List.of());
        }
        var edges = jdbc.query("""
                SELECT r.id, r.source_id, r.target_id, r.relation_type, r.relation_key, r.relation_name
                FROM eam_baseline_member m
                JOIN eam_relation_version r ON r.org_id = m.org_id AND r.source_id = m.asset_id
                    AND r.source_version = m.version_number
                JOIN eam_baseline_member t ON t.org_id = r.org_id AND t.baseline_id = m.baseline_id
                    AND t.asset_id = r.target_id
                WHERE m.org_id = ? AND m.baseline_id = ? ORDER BY r.source_id, r.target_id, r.relation_type
                """, (rs, row) -> new Edge(rs.getString("id"), rs.getString("source_id"), rs.getString("target_id"),
                rs.getString("relation_type"), rs.getString("relation_key"), rs.getString("relation_name")),
                org, baseline);
        var graph = new Graph(nodes, edges);
        return business ? businessGraph(graph, businessView, compact) : graph;
    }

    private static final Set<String> OBJECT_REFS = Set.of("businessObject", "parentCode");
    private static final java.util.Map<String, Set<String>> PRIMARY = java.util.Map.of(
            "object", Set.of("BUSINESS_OBJECT"), "domain", Set.of("DOMAIN"), "entity", Set.of("BUSINESS_OBJECT", "ENTITY"),
            "product", Set.of("PRODUCT"), "market", Set.of("MARKET"), "capability", Set.of("CAPABILITY", "DOMAIN"));

    Graph businessGraph(Graph graph, String view, boolean compact) {
        Set<String> primary = PRIMARY.getOrDefault(view, Set.of());
        List<String> referenceKeys = switch (view) {
            case "domain" -> List.of("domainCode", "domainName", "businessDomain");
            case "entity" -> List.of("inputEntities", "outputEntities");
            case "capability" -> List.of("capability", "capabilities");
            case "market" -> List.of("customers", "channels", "partners");
            default -> List.of();
        };
        var ids = new HashSet<String>();
        var focus = new HashSet<String>();
        for (var asset : graph.nodes()) {
            if (!"BUSINESS".equals(asset.domain())) continue;
            ids.add(asset.id());
            if (primary.contains(asset.type())) focus.add(asset.id());
        }
        var nodes = new ArrayList<Asset>();
        var edges = new ArrayList<Edge>();
        var linked = new HashSet<String>();
        for (var edge : graph.edges()) {
            if (!ids.contains(edge.sourceId()) || !ids.contains(edge.targetId())) continue;
            if (!primary.isEmpty() && !focus.contains(edge.sourceId()) && !focus.contains(edge.targetId())) continue;
            edges.add(edge);
            linked.add(edge.sourceId());
            linked.add(edge.targetId());
        }
        for (var asset : graph.nodes()) {
            if (!ids.contains(asset.id())) continue;
            if (compact && "object".equals(view)) {
                if (focus.contains(asset.id()) || linked.contains(asset.id()) || asset.attributes().hasNonNull("businessObject")
                        || ("ENTITY".equals(asset.type()) && asset.attributes().hasNonNull("parentCode"))) nodes.add(asset);
                continue;
            }
            boolean marketReference = compact && "market".equals(view) && !focus.contains(asset.id());
            if (primary.isEmpty() || (!marketReference && !"PROCESS".equals(asset.type()))) {
                nodes.add(asset);
                continue;
            }
            // 保留没有正式关系边的反向属性引用。
            var refs = json.createObjectNode();
            for (var key : referenceKeys) {
                if (asset.attributes().hasNonNull(key)) refs.set(key, asset.attributes().get(key));
            }
            if (linked.contains(asset.id()) || !refs.isEmpty()) {
                nodes.add(new Asset(asset.id(), asset.code(), asset.name(), asset.domain(), asset.type(), asset.status(),
                        asset.version(), asset.orgId(), refs, asset.updatedAt()));
            }
        }
        return new Graph(nodes, edges);
    }

    Graph withProductCategories(String org, String baseline, Graph graph) {
        record Path(String line, String group) {}
        var products = new HashMap<String, Asset>();
        for (var asset : graph.nodes()) {
            if ("PRODUCT".equals(asset.type()) && "基础产品".equals(asset.attributes().path("productTier").asText())
                    && !asset.attributes().hasNonNull("parentCode")) products.put(asset.id(), asset);
        }
        for (var edge : graph.edges()) {
            if ("PART_OF".equals(edge.type())) products.remove(edge.sourceId());
        }
        if (products.isEmpty()) return graph;
        var nodes = new ArrayList<>(graph.nodes());
        var edges = new ArrayList<>(graph.edges());
        var categories = new HashMap<Path, String>();
        var seen = new HashSet<String>();
        // 发布资产不保存原始列，只采用所选基线当时已发布的最近一次分类。
        jdbc.query("""
                SELECT i.asset_id, r.cells_json FROM eam_batch_item i
                JOIN eam_source_row r ON r.org_id=i.org_id AND r.batch_id=i.batch_id AND r.id=i.source_row_id
                JOIN eam_import_batch b ON b.org_id=i.org_id AND b.id=i.batch_id
                JOIN eam_baseline src ON src.org_id=b.org_id AND src.id=b.published_baseline_id
                JOIN eam_baseline selected ON selected.org_id=i.org_id AND selected.id=?
                WHERE i.org_id=? AND i.asset_type='PRODUCT' AND b.state='PUBLISHED'
                  AND i.state='READY' AND i.action IN ('NEW','UPDATE')
                  AND src.sequence_number<=selected.sequence_number
                ORDER BY src.sequence_number DESC, r.row_no, i.id
                """, rs -> {
            var product = products.get(rs.getString(1));
            if (product == null || !seen.add(product.id())) return;
            var cells = node(rs.getString(2));
            String line = cells.path("产品线").asText("").strip();
            String group = cells.path("产品组").asText("").strip();
            if (line.isBlank() || group.isBlank()) return;
            String parent = product.attributes().path("parentName").asText("").strip();
            if (!parent.isBlank() && !parent.equals(group)) return;
            String lineId = categories.computeIfAbsent(new Path(line, ""), key ->
                    addProductCategory(nodes, org, "产品线", line));
            String groupId = categories.computeIfAbsent(new Path(line, group), key -> {
                String id = addProductCategory(nodes, org, "产品组", group);
                edges.add(new Edge("tree:" + id, id, lineId, "TREE_PARENT"));
                return id;
            });
            edges.add(new Edge("tree:" + product.id(), product.id(), groupId, "TREE_PARENT"));
        }, baseline, org);
        return new Graph(nodes, edges);
    }

    private String addProductCategory(List<Asset> nodes, String org, String tier, String name) {
        String id = "category:" + nodes.size();
        nodes.add(new Asset(id, id, name, "BUSINESS", "PRODUCT_CATEGORY", "READ_ONLY", 0, org,
                json.createObjectNode().put("productTier", tier), null));
        return id;
    }

    Graph withTaskParents(String org, Graph graph) {
        record Activity(String topic, String name) {}
        record Reference(String sheet, String number) {}
        var tasks = new HashMap<String, Asset>();
        var activities = new HashMap<Activity, String>();
        var activityIds = new HashSet<String>();
        for (var asset : graph.nodes()) {
            if (!"PROCESS".equals(asset.type())) continue;
            var attrs = asset.attributes();
            var topic = attrs.path("topic").asText("");
            if (topic.isBlank()) continue;
            if ("L3".equals(attrs.path("level").asText())) {
                activityIds.add(asset.id());
                activities.merge(new Activity(topic, asset.name().strip()), asset.id(), (a, b) -> "");
            } else if ("L4".equals(attrs.path("level").asText()) && !attrs.hasNonNull("parentCode")) {
                tasks.put(asset.id(), asset);
            }
        }
        for (var edge : graph.edges()) {
            if ("PART_OF".equals(edge.type()) && activityIds.contains(edge.targetId())) tasks.remove(edge.sourceId());
        }
        if (tasks.isEmpty()) return graph;
        var references = new HashMap<Reference, String>();
        jdbc.query("""
                SELECT r.sheet_id, r.cells_json FROM eam_source_row r JOIN eam_import_batch b
                ON b.org_id=r.org_id AND b.id=r.batch_id
                WHERE r.org_id=? AND b.state='PUBLISHED' AND r.disposition='L3_REFERENCE'
                """, rs -> {
            var cells = node(rs.getString(2));
            String number = cells.path("序号").asText(cells.path("编号").asText("")).strip();
            String name = cells.path("流程名称").asText("").strip();
            references.merge(new Reference(rs.getString(1), number), name, (a,b) -> a.equals(b) ? a : "");
        }, org);
        var parents = new HashMap<String, String>();
        jdbc.query("""
                SELECT i.asset_id, i.sheet_id FROM eam_batch_item i JOIN eam_import_batch b
                ON b.org_id=i.org_id AND b.id=i.batch_id
                WHERE i.org_id=? AND b.state='PUBLISHED' AND i.asset_type='PROCESS' AND i.level='L4'
                """, rs -> {
            var task = tasks.get(rs.getString(1));
            if (task == null) return;
            var attrs = task.attributes();
            String number = attrs.path("orderNo").asText("").strip();
            int split = number.lastIndexOf('-');
            if (split <= 0) return;
            String name = references.get(new Reference(rs.getString(2), number.substring(0, split)));
            if (name == null || name.isBlank()) return;
            String topic = attrs.path("topic").asText();
            var parent = activities.get(new Activity(topic, name));
            if (parent == null) parent = activities.get(new Activity(topic, name.replaceFirst("[（(][^（）()]*[）)]$", "").strip()));
            if (parent != null) parents.merge(task.id(), parent, (a,b) -> a.equals(b) ? a : "");
        }, org);
        // 来源推导仅供目录展示，不写入已发布关系和历史版本。
        var edges = new ArrayList<>(graph.edges());
        parents.forEach((task, parent) -> {
            if (!parent.isBlank()) edges.add(new Edge("tree:" + task, task, parent, "TREE_PARENT"));
        });
        return new Graph(graph.nodes(), edges);
    }

    String baseline(String org, boolean lock) {
        return jdbc.queryForObject("SELECT current_baseline_id FROM eam_org_scope WHERE org_id = ?"
                + (lock ? " FOR UPDATE" : ""), String.class, org);
    }

    void audit(CurrentUser actor, String action, String type, String entity, Object details) {
        jdbc.update("""
                INSERT INTO eam_audit (id, org_id, actor_id, action, entity_type, entity_id, occurred_at, details_json, client_ip, page_path)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, id(), actor.orgId(), actor.id(), action, type, entity, now(), encode(details),
                com.eam.support.AuditContext.ip(), com.eam.support.AuditContext.page());
        if (type.equals("BASELINE") && action.endsWith("PUBLISHED")) {
            notify(actor,"BASELINE","基线已发布 · "+entity,"/governance?tab=baselines",null);
            notify(actor,"ASSET","资产版本已更新 · "+entity,"/governance?tab=published",null);
        } else if (Set.of("CHANGE_SUBMITTED","IMPORT_SUBMITTED","ER_IMPORT_SUBMITTED").contains(action)) {
            notify(actor,"APPROVAL","待审批 · "+entity,"/workbench?tab=pending","REVIEWER");
        } else if (type.equals("CHANGE") && Set.of("CHANGE_APPROVE","CHANGE_RETURN","CHANGE_REJECT").contains(action)) {
            jdbc.update("""
                INSERT INTO eam_inbox(org_id,user_id,message_key,category,title,destination,urgent,occurred_at)
                SELECT org_id,author_id,?,'APPROVAL',?,'/governance?tab=changes',false,CURRENT_TIMESTAMP FROM eam_change WHERE org_id=? AND id=?
                """,id(),(action.equals("CHANGE_APPROVE")?"审批通过 · ":"审批退回 · ")+entity,actor.orgId(),entity);
        }
    }

    void notify(CurrentUser actor,String category,String title,String destination,String role) {
        jdbc.update("""
            INSERT INTO eam_inbox(org_id,user_id,message_key,category,title,destination,urgent,occurred_at)
            SELECT org_id,id,?,?,?,?,false,CURRENT_TIMESTAMP FROM eam_user WHERE org_id=? AND active=true AND (?='' OR role=?)
            """,id(),category,title,destination,actor.orgId(),role==null?"":role,role);
    }

    List<Audit> audit(CurrentUser actor, boolean adminView) {
        return jdbc.query("""
                SELECT a.*, u.display_name FROM eam_audit a JOIN eam_user u ON u.id = a.actor_id
                LEFT JOIN eam_change c ON c.org_id = a.org_id AND c.id = a.entity_id AND a.entity_type = 'CHANGE'
                WHERE a.org_id = ? AND (? = TRUE OR a.entity_type = 'BASELINE'
                    OR (a.entity_type = 'CHANGE' AND (? = TRUE OR c.author_id = ?)))
                ORDER BY a.occurred_at DESC, a.id LIMIT 500
                """, (rs, row) -> new Audit(rs.getString("id"), rs.getString("action"), rs.getString("entity_type"),
                rs.getString("entity_id"), rs.getString("display_name"), rs.getString("actor_id"),
                rs.getObject("occurred_at", OffsetDateTime.class), node(rs.getString("details_json"))),
                actor.orgId(), adminView, Governance.canReadAll(actor), actor.id());
    }

    void outbox(String org, String type, String aggregate, int round, Object payload) {
        jdbc.update("""
                INSERT INTO eam_outbox (id, org_id, event_type, aggregate_id, aggregate_revision, payload_json, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, id(), org, type, aggregate, round, encode(payload), now());
    }

    String projectStatus(String org, String projectId) {
        if (projectId == null) {
            return null;
        }
        try {
            return one(jdbc.query("SELECT status FROM eam_project WHERE org_id = ? AND id = ?",
                    (rs, row) -> rs.getString("status"), org, projectId), "Project");
        } catch (DataAccessException ex) {
            // The project table belongs to the independently migrated operations module.
            Throwable cause = ex.getMostSpecificCause();
            if (cause instanceof java.sql.SQLException sql && Set.of("42P01", "42S02").contains(sql.getSQLState())) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Project registry is unavailable");
            }
            throw ex;
        }
    }

    void requireRelationTargets(String org, String source, List<Relation> relations) {
        String baseline = baseline(org, false);
        for (Relation relation : relations) {
            if (source.equals(relation.targetId())) {
                throw error(HttpStatus.UNPROCESSABLE_ENTITY, "A relation cannot target its own asset");
            }
            if (baseline == null || !Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS (
                        SELECT 1 FROM eam_baseline_member
                        WHERE org_id = ? AND baseline_id = ? AND asset_id = ?
                    )
                    """, Boolean.class, org, baseline, relation.targetId()))) {
                throw error(HttpStatus.UNPROCESSABLE_ENTITY, "Relation target is unavailable in the current baseline");
            }
        }
    }

    JsonNode attributes(JsonNode value) {
        if (value == null) {
            return json.createObjectNode();
        }
        if (!value.isObject() || encode(value).length() > 65_536) {
            throw error(HttpStatus.BAD_REQUEST, "Attributes must be a JSON object of at most 65536 characters");
        }
        return value;
    }

    JsonNode node(String value) {
        return value == null ? null : decode(value, JsonNode.class);
    }

    <T> T decode(String value, Class<T> type) {
        try {
            return json.readValue(value, type);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Invalid stored " + type.getSimpleName(), ex);
        }
    }

    String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Could not serialize stored data", ex);
        }
    }

    static String domain(String value) {
        if (!DOMAINS.contains(value == null ? "" : value)) {
            throw error(HttpStatus.BAD_REQUEST, "Invalid architecture domain");
        }
        return value;
    }

    static String code(String value) {
        String normalized = text(value, "code", 64).toUpperCase(Locale.ROOT);
        if (!normalized.matches("[A-Z0-9][A-Z0-9._-]{0,63}")) {
            throw error(HttpStatus.BAD_REQUEST, "Invalid asset code");
        }
        return normalized;
    }

    static String resourceId(String value, String field) {
        if (value == null || !value.matches("[a-zA-Z0-9][a-zA-Z0-9_-]{0,35}")) {
            throw error(HttpStatus.BAD_REQUEST, "Invalid " + field);
        }
        return value;
    }

    static String text(String value, String field, int max) {
        if (value == null || value.isBlank() || value.length() > max || value.indexOf('\0') >= 0) {
            throw error(HttpStatus.BAD_REQUEST, field + " must be non-blank and at most " + max + " characters");
        }
        return value.strip();
    }

    static <T> T one(List<T> values, String label) {
        return values.stream().findFirst().orElseThrow(() -> error(HttpStatus.NOT_FOUND, label + " not found"));
    }

    static ResponseStatusException error(HttpStatus status, String reason) {
        return new ResponseStatusException(status, reason);
    }

    static OffsetDateTime now() {
        return OffsetDateTime.now(ZoneOffset.UTC);
    }

    static String id() {
        return UUID.randomUUID().toString();
    }
}
