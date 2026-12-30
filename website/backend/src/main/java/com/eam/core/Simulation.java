package com.eam.core;

import static com.eam.core.CoreData.*;
import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.NOT_FOUND;

import com.eam.core.CoreData.Asset;
import com.eam.core.CoreData.Edge;
import com.eam.core.CoreData.Graph;
import com.eam.core.Modeling.DraftRow;
import com.eam.security.Access.CurrentUser;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class Simulation {
    private static final int MAX_DEPTH = 10;
    private static final int NODE_LIMIT = 1000;
    private final CoreData data;
    private final RelationTypes relationTypes;

    Simulation(CoreData data, RelationTypes relationTypes) {
        this.data = data;
        this.relationTypes = relationTypes;
    }

    record Request(String assetId, Integer maxDepth, String scenario, SimulationAssessment.Plan plan) {
        Request(String assetId, Integer maxDepth, String scenario) { this(assetId, maxDepth, scenario, null); }
    }
    record Step(String edgeId, String from, String to, String type, String direction) {}
    record Impact(String assetId, String name, String domain, int depth, List<Step> path) {}
    record Result(List<Impact> impactedAssets, int directCount, int indirectCount, int totalCount,
                  String riskLevel, boolean truncated, String algorithmVersion, SimulationAssessment assessment) {}
    record Comparison(Result before, Result proposed, List<Relation> removedRelations) {}
    record Run(String id, String assetId, String assetName, String baselineId, int maxDepth, String scenario, String status,
               OffsetDateTime createdAt, String riskLevel, int affectedCount, Result result,
               String notes, String emergencyPlan, String conclusion, String caseId, int revision) {}
    private record Link(String target, Edge edge, boolean outgoing) {}
    private record Visit(String assetId, List<Step> path) {}

    private static final String RUNS = """
            SELECT r.*, v.asset_name FROM eam_simulation_run r
            JOIN eam_baseline_member m ON m.org_id = r.org_id AND m.baseline_id = r.baseline_id AND m.asset_id = r.asset_id
            JOIN eam_asset_version v ON v.org_id = m.org_id AND v.asset_id = m.asset_id AND v.version_number = m.version_number
            WHERE r.org_id = ?
            """;

    List<Run> runs(String org) {
        return data.jdbc.query(RUNS + " ORDER BY r.created_at DESC, r.id", this::runRow, org);
    }

    Run run(String org, String id) {
        return one(data.jdbc.query(RUNS + " AND r.id = ?", this::runRow, org, id), "Simulation run");
    }

    @Transactional
    public Run run(CurrentUser actor, Request request) {
        String assetId = resourceId(request.assetId(), "assetId");
        int depth = request.maxDepth() == null ? 3 : request.maxDepth();
        if (depth < (request.plan() == null ? 1 : 0) || depth > MAX_DEPTH) {
            throw error(BAD_REQUEST, "遍历深度支持 1 至 10 层，新方案可用 0 表示全部层级");
        }
        String scenario = request.scenario() == null ? "IMPACT_ANALYSIS" : text(request.scenario(), "scenario", 200);
        String org = actor.orgId();
        String baseline = data.baseline(org, false);
        var graph = data.graph(org, baseline);
        if (graph.nodes().stream().noneMatch(asset -> asset.id().equals(assetId))) {
            throw error(NOT_FOUND, "Asset not found");
        }
        var plan = request.plan();
        var roots = plan == null ? List.of(assetId) : plan.validate(data, org, graph, assetId);
        var result = traverse(graph, roots, depth, relationTypes.impactModes());
        if (plan != null) {
            var assessment = SimulationAssessment.evaluate(data, org, plan, graph, result);
            result = new Result(result.impactedAssets(), result.directCount(), result.indirectCount(), result.totalCount(),
                    assessment.level(), result.truncated(), "multi-bfs-risk-v2", assessment);
        }
        String runId = id();
        data.jdbc.update("""
                INSERT INTO eam_simulation_run (id, org_id, actor_id, asset_id, baseline_id, max_depth, scenario, result_json, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, runId, org, actor.id(), assetId, baseline, depth, scenario, data.encode(result), now());
        data.audit(actor, "SIMULATION_COMPLETED", "SIMULATION", runId, Map.of("assetId", assetId, "baselineId", baseline));
        return run(org, runId);
    }

    Comparison compare(String org, Graph current, DraftRow draft) {
        var proposedNodes = new ArrayList<>(current.nodes());
        proposedNodes.removeIf(asset -> asset.id().equals(draft.assetId()));
        proposedNodes.add(new Asset(draft.assetId(), draft.code(), draft.name(), draft.domain(), draft.type(), "PROPOSED",
                draft.baseVersion() == null ? 1 : draft.baseVersion() + 1, org, draft.attributes(), draft.updatedAt()));
        var proposedEdges = new ArrayList<Edge>();
        var removed = new ArrayList<Relation>();
        var retained = new HashSet<String>();
        var outgoing = new HashSet<String>();
        for (Relation relation : draft.relations()) {
            outgoing.add(relationKey(relation) + "|" + relation.targetId());
        }
        for (Edge edge : current.edges()) {
            if (!edge.sourceId().equals(draft.assetId())) {
                proposedEdges.add(edge);
                continue;
            }
            var relation = new Relation(edge.targetId(), edge.type());
            String key = relationKey(relation) + "|" + edge.targetId();
            if (outgoing.contains(key)) {
                proposedEdges.add(edge);
                retained.add(key);
            } else {
                removed.add(relation);
            }
        }
        for (Relation relation : draft.relations()) {
            if (!retained.contains(relationKey(relation) + "|" + relation.targetId())) {
                proposedEdges.add(new Edge(id(), draft.assetId(), relation.targetId(), relation.type()));
            }
        }
        var modes = relationTypes.impactModes();
        return new Comparison(compute(current, draft.assetId(), 3, modes),
                compute(new Graph(proposedNodes, proposedEdges), draft.assetId(), 3, modes), removed);
    }

    private Run runRow(ResultSet rs, int row) throws SQLException {
        var result = data.decode(rs.getString("result_json"), Result.class);
        return new Run(rs.getString("id"), rs.getString("asset_id"), rs.getString("asset_name"),
                rs.getString("baseline_id"), rs.getInt("max_depth"), rs.getString("scenario"), "COMPLETED",
                rs.getObject("created_at", OffsetDateTime.class), result.riskLevel(), result.totalCount(), result, rs.getString("report_notes"),
                rs.getString("emergency_plan"), rs.getString("comparison_json"), rs.getString("case_id"), rs.getInt("report_revision"));
    }

    private static String relationKey(Relation relation) {
        return relation.relationKey() == null || relation.relationKey().isBlank()
                ? relation.type().toLowerCase(java.util.Locale.ROOT) : relation.relationKey();
    }

    private static Result compute(Graph graph, String root, int maxDepth, Map<String, String> impactModes) {
        return traverse(graph, List.of(root), maxDepth, impactModes);
    }

    static Result traverse(Graph graph, List<String> roots, int maxDepth) {
        return traverse(graph, roots, maxDepth, null);
    }

    static Result traverse(Graph graph, List<String> roots, int maxDepth, Map<String, String> impactModes) {
        var assets = graph.nodes().stream().collect(Collectors.toMap(Asset::id, asset -> asset));
        var adjacency = new HashMap<String, List<Link>>();
        for (Edge edge : graph.edges()) {
            adjacency.computeIfAbsent(edge.sourceId(), key -> new ArrayList<>()).add(new Link(edge.targetId(), edge, true));
            adjacency.computeIfAbsent(edge.targetId(), key -> new ArrayList<>()).add(new Link(edge.sourceId(), edge, false));
        }
        var impacted = new ArrayList<Impact>();
        var queue = new ArrayDeque<Visit>();
        var seen = new HashSet<String>();
        for (String root : roots) if (seen.add(root)) queue.add(new Visit(root, List.of()));
        int direct = 0;
        boolean truncated = false;
        while (!queue.isEmpty()) {
            var visit = queue.remove();
            if (maxDepth > 0 && visit.path().size() >= maxDepth) {
                continue;
            }
            for (Link link : adjacency.getOrDefault(visit.assetId(), List.of())) {
                if (impactModes != null) {
                    String mode = impactModes.getOrDefault(RelationTypes.normalize(link.edge().type()), "NONE");
                    boolean allowed = switch (mode) {
                        case "BOTH" -> true;
                        case "FORWARD" -> link.outgoing();
                        case "REVERSE" -> !link.outgoing();
                        default -> false;
                    };
                    if (!allowed) continue;
                }
                if (!assets.containsKey(link.target()) || !seen.add(link.target())) {
                    continue;
                }
                if (impacted.size() >= NODE_LIMIT) {
                    truncated = true;
                    queue.clear();
                    break;
                }
                var path = new ArrayList<>(visit.path());
                path.add(new Step(link.edge().id(), visit.assetId(), link.target(), link.edge().type(),
                        link.outgoing() ? "OUTBOUND" : "INBOUND"));
                var asset = assets.get(link.target());
                impacted.add(new Impact(asset.id(), asset.name(), asset.domain(), path.size(), path));
                direct += path.size() == 1 ? 1 : 0;
                queue.add(new Visit(asset.id(), path));
            }
        }
        int total = impacted.size();
        String risk = total >= 10 || truncated ? "HIGH" : total >= 3 ? "MEDIUM" : total > 0 ? "LOW" : "NONE";
        return new Result(impacted, direct, total - direct, total, risk, truncated, "graph-bfs-v1", null);
    }
}
