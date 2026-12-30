package com.eam.core;

import static com.eam.core.CoreData.error;
import static com.eam.core.CoreData.resourceId;

import com.eam.security.Access;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
class CoreController {
    private final CoreData data;
    private final Modeling modeling;
    private final Governance governance;
    private final Releases releases;
    private final Simulation simulation;
    private final Reports reports;
    private final ProcessDiagramService processDiagrams;
    private final ProcessSourceDiagramService processSources;
    private final ProcessScenarioService processScenarios;

    CoreController(CoreData data, Modeling modeling, Governance governance, Releases releases, Simulation simulation,
                   Reports reports, ProcessDiagramService processDiagrams, ProcessSourceDiagramService processSources,
                   ProcessScenarioService processScenarios) {
        this.data = data;
        this.modeling = modeling;
        this.governance = governance;
        this.releases = releases;
        this.simulation = simulation;
        this.reports = reports;
        this.processDiagrams = processDiagrams;
        this.processSources = processSources;
        this.processScenarios = processScenarios;
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ProblemDetail> errorResponse(ResponseStatusException ex) {
        var problem = ex.getBody();
        problem.setProperty("message", ex.getReason());
        return ResponseEntity.status(ex.getStatusCode()).headers(ex.getHeaders()).body(problem);
    }

    @GetMapping("/modeling/assets")
    Object assets(@RequestParam(required = false) String domain,
                  @RequestParam(required = false) Integer page,
                  @RequestParam(required = false) Integer pageSize,
                  @RequestParam(required = false) String keyword,
                  @RequestParam(required = false) String type,
                  @RequestParam(required = false) String types,
                  @RequestParam(required = false) String status,
                  @RequestParam(required = false) String level,
                  @RequestParam(defaultValue = "") String projection) {
        String org = Access.user().orgId();
        String baseline = data.baseline(org, false);
        boolean paged = page != null || pageSize != null || (keyword != null && !keyword.isBlank())
                || (type != null && !type.isBlank()) || (types != null && !types.isBlank())
                || (status != null && !status.isBlank()) || (level != null && !level.isBlank());
        String view = !paged && ("labels".equals(projection) || "summary".equals(projection)) ? projection : "";
        List<CoreData.Asset> rows = data.assets(org, baseline, domain == null ? "" : CoreData.domain(domain), view);
        if (!paged) return rows;
        java.util.Set<String> allowedTypes = types == null || types.isBlank() ? java.util.Set.of()
                : java.util.Arrays.stream(types.split(",")).map(String::strip).filter(value -> !value.isBlank())
                        .collect(java.util.stream.Collectors.toSet());
        String needle = keyword == null ? "" : keyword.strip().toLowerCase(java.util.Locale.ROOT);
        List<CoreData.Asset> scoped = rows.stream().filter(asset -> {
            if (!allowedTypes.isEmpty() && !allowedTypes.contains(asset.type())) return false;
            if (status != null && !status.isBlank() && !status.equals(asset.status())) return false;
            if (level != null && !level.isBlank()) {
                String value = asset.attributes() == null ? "" : asset.attributes().path("level").asText("");
                if (!level.equals(value)) return false;
            }
            if (needle.isBlank()) return true;
            String owner = asset.attributes() == null ? "" : asset.attributes().path("owner").asText("");
            String itemLevel = asset.attributes() == null ? "" : asset.attributes().path("level").asText("");
            return java.util.Arrays.asList(asset.name(), asset.code(), owner, itemLevel, asset.type()).stream()
                    .filter(java.util.Objects::nonNull).anyMatch(value -> value.toLowerCase(java.util.Locale.ROOT).contains(needle));
        }).toList();
        List<String> availableTypes = scoped.stream().map(CoreData.Asset::type).distinct().sorted().toList();
        List<CoreData.Asset> filtered = scoped.stream().filter(asset -> type == null || type.isBlank() || type.equals(asset.type())).toList();
        int p = Math.max(1, page == null ? 1 : page);
        int size = Math.max(1, Math.min(200, pageSize == null ? 50 : pageSize));
        int from = Math.min((p - 1) * size, filtered.size());
        int to = Math.min(from + size, filtered.size());
        var result = new java.util.LinkedHashMap<String, Object>();
        result.put("items", new java.util.ArrayList<>(filtered.subList(from, to)));
        result.put("total", filtered.size());
        result.put("page", p);
        result.put("pageSize", size);
        result.put("baselineId", baseline);
        result.put("types", availableTypes);
        return result;
    }

    @GetMapping("/modeling/assets/{id}")
    CoreData.Asset asset(@PathVariable String id, @RequestParam(required = false) Integer version) {
        String org = Access.user().orgId();
        String asset = resourceId(id, "assetId");
        if (version != null && version < 1) {
            throw error(HttpStatus.BAD_REQUEST, "version must be positive");
        }
        return version == null ? data.currentAsset(org, asset) : data.version(org, asset, version).asset();
    }

    @GetMapping(value = "/data/assets/{id}/ddl", produces = MediaType.TEXT_PLAIN_VALUE)
    ResponseEntity<String> ddl(@PathVariable String id, @RequestParam(defaultValue = "postgresql") String dialect) {
        if (!List.of("postgresql", "mysql").contains(dialect)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Dialect must be postgresql or mysql");
        }
        var asset = data.currentAsset(Access.user().orgId(), resourceId(id, "assetId"));
        String sql = buildDdl(asset, dialect);
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                .filename(asset.code() + "-" + dialect + ".sql", StandardCharsets.UTF_8).build().toString()).body(sql);
    }

    private String buildDdl(CoreData.Asset asset, String dialect) {
        boolean postgres = "postgresql".equals(dialect);
        String quote = postgres ? "\"" : "`";
        var columns = new java.util.ArrayList<String>();
        var attributes = asset.attributes();
        var raw = attributes == null ? null : attributes.get("columns");
        if (raw != null && raw.isTextual() && !raw.textValue().isBlank()) {
            for (String line : raw.textValue().lines().toList()) {
                String[] parts = line.trim().replaceAll(" +", " ").split(" ", 2);
                if (parts.length == 2 && parts[0].matches("[A-Za-z_][A-Za-z0-9_]*")) {
                    columns.add(quote + parts[0] + quote + " " + parts[1].trim());
                }
            }
        } else if (raw != null && raw.isArray()) {
            for (var column : raw) {
                if (column.hasNonNull("name") && column.hasNonNull("type")) {
                    columns.add(quote + column.get("name").asText() + quote + " " + column.get("type").asText());
                }
            }
        }
        if (columns.isEmpty()) {
            columns.add(quote + "id" + quote + (postgres ? " BIGSERIAL PRIMARY KEY" : " BIGINT AUTO_INCREMENT PRIMARY KEY"));
            columns.add(quote + "code" + quote + " VARCHAR(64) NOT NULL");
            columns.add(quote + "name" + quote + " VARCHAR(200) NOT NULL");
            columns.add(quote + "created_at" + quote + (postgres ? " TIMESTAMPTZ NOT NULL DEFAULT now()" : " DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP"));
        }
        String nl = System.lineSeparator();
        return "CREATE TABLE " + quote + asset.code().toLowerCase() + quote + " (" + nl + "  "
                + String.join("," + nl + "  ", columns) + nl + ");" + nl;
    }

    @GetMapping("/modeling/process/scenarios")
    Map<String, Object> processScenarios(@RequestParam(required = false) String baselineId) {
        return processScenarios.scenarios(Access.user(), baselineId);
    }

    @GetMapping("/modeling/process/scenarios/{topic}")
    Map<String, Object> processScenario(@PathVariable String topic,
                                        @RequestParam(required = false) String baselineId) {
        return processScenarios.scenario(Access.user(), baselineId, topic);
    }

    @GetMapping("/modeling/process/assets/{id}")
    CoreData.Asset processAsset(@PathVariable String id, @RequestParam(required = false) String baselineId) {
        return processScenarios.asset(Access.user(), baselineId, id);
    }

    @GetMapping("/modeling/assets/{id}/process-diagrams")
    List<Map<String, Object>> processDiagrams(@PathVariable String id) {
        return processSources.merged(Access.user(), resourceId(id, "assetId"));
    }

    @PostMapping("/admin/process-diagrams/rebuild")
    Map<String, Object> rebuildProcessDiagrams() {
        Access.require("ADMIN");
        return processDiagrams.rebuild(Access.user());
    }

    @GetMapping("/admin/process-diagrams/summary")
    List<Map<String, Object>> processDiagramSummary() {
        Access.require("ADMIN");
        return processDiagrams.summary(Access.user());
    }

    @GetMapping("/modeling/assets/{id}/versions")
    List<CoreData.VersionSummary> assetVersions(@PathVariable String id) {
        return data.versions(Access.user().orgId(), resourceId(id, "assetId"));
    }

    @GetMapping("/modeling/assets/{id}/versions/{version}")
    CoreData.Version assetVersion(@PathVariable String id, @PathVariable int version) {
        return data.version(Access.user().orgId(), resourceId(id, "assetId"), version);
    }

    @GetMapping("/modeling/graph")
    Object graph(@RequestParam(defaultValue = "false") boolean processTree,
                 @RequestParam(defaultValue = "false") boolean productTree,
                 @RequestParam(defaultValue = "") String businessView,
                 @RequestParam(required = false) String baselineId,
                 @RequestParam(defaultValue = "false") boolean compact,
                 @RequestParam(required = false) String knownBaselineId) {
        String org = Access.user().orgId();
        String baseline = baselineId == null ? data.baseline(org, false) : resourceId(baselineId, "baselineId");
        if (compact && baseline != null && baseline.equals(knownBaselineId)) return ResponseEntity.noContent().build();
        var graph = data.graph(org, baseline, businessView, compact);
        if (productTree) graph = data.withProductCategories(org, baseline, graph);
        else if (processTree) graph = data.withTaskParents(org, graph);
        if (!compact) return graph;
        return new GraphView(baseline, graph.nodes(), graph.edges());
    }

    record GraphView(String baselineId, List<CoreData.Asset> nodes, List<CoreData.Edge> edges) {}

    record RelationView(String id, String sourceId, String sourceCode, String sourceName, String sourceType,
                        String targetId, String targetCode, String targetName, String targetType, String type,
                        String relationKey, String sourceRelationId, String name, String rawType,
                        com.fasterxml.jackson.databind.JsonNode metadata) {}

    @GetMapping("/modeling/relations")
    List<RelationView> relations(@RequestParam(required = false) String assetId,
                                 @RequestParam(required = false) String baselineId) {
        String org = Access.user().orgId();
        String baseline = baselineId == null || baselineId.isBlank() ? data.baseline(org, false) : resourceId(baselineId, "baselineId");
        if (baseline == null) return List.of();
        String asset = assetId == null || assetId.isBlank() ? null : resourceId(assetId, "assetId");
        String filter = asset == null ? "" : " AND (r.source_id = ? OR r.target_id = ?)";
        Object[] args = asset == null ? new Object[] {baseline, baseline, org} : new Object[] {baseline, baseline, org, asset, asset};
        return data.jdbc.query("""
                SELECT r.id, r.source_id, sa.code AS source_code, sv.asset_name AS source_name, sa.asset_type AS source_type,
                    r.target_id, ta.code AS target_code, tv.asset_name AS target_name, ta.asset_type AS target_type,
                    r.relation_type, r.relation_key, r.source_relation_id, r.relation_name, r.raw_type, r.metadata_json
                FROM eam_relation_version r
                JOIN eam_baseline_member sm ON sm.org_id = r.org_id AND sm.baseline_id = ? AND sm.asset_id = r.source_id
                    AND sm.version_number = r.source_version
                JOIN eam_asset sa ON sa.org_id = r.org_id AND sa.id = r.source_id
                JOIN eam_asset_version sv ON sv.org_id = r.org_id AND sv.asset_id = r.source_id AND sv.version_number = r.source_version
                JOIN eam_baseline_member tm ON tm.org_id = r.org_id AND tm.baseline_id = ? AND tm.asset_id = r.target_id
                JOIN eam_asset ta ON ta.org_id = r.org_id AND ta.id = r.target_id
                JOIN eam_asset_version tv ON tv.org_id = r.org_id AND tv.asset_id = r.target_id AND tv.version_number = tm.version_number
                WHERE r.org_id = ?""" + filter + """
                 ORDER BY r.source_id, r.relation_type, r.target_id, r.id
                """, (rs, row) -> new RelationView(rs.getString("id"), rs.getString("source_id"), rs.getString("source_code"),
                rs.getString("source_name"), rs.getString("source_type"), rs.getString("target_id"), rs.getString("target_code"),
                rs.getString("target_name"), rs.getString("target_type"), rs.getString("relation_type"),
                rs.getString("relation_key"), rs.getString("source_relation_id"), rs.getString("relation_name"),
                rs.getString("raw_type"), data.node(rs.getString("metadata_json"))), args);
    }

    @GetMapping("/modeling/drafts")
    List<Modeling.Draft> drafts() {
        return modeling.drafts(Access.user());
    }

    @PostMapping("/modeling/drafts")
    @ResponseStatus(HttpStatus.CREATED)
    Modeling.Draft createDraft(@RequestBody Modeling.NewDraft request) {
        Access.require("ADMIN", "DESIGNER");
        return modeling.create(Access.user(), request);
    }

    @PatchMapping("/modeling/drafts/{id}")
    Modeling.Draft editDraft(@PathVariable String id, @RequestBody Modeling.EditDraft request,
                             @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        Access.require("ADMIN", "DESIGNER");
        if (ifMatch != null && !ifMatch.equals("\"" + request.revision() + "\"")) {
            throw error(HttpStatus.BAD_REQUEST, "If-Match must match the body revision");
        }
        return modeling.edit(Access.user(), resourceId(id, "draftId"), request);
    }

    @PostMapping("/governance/changes")
    @ResponseStatus(HttpStatus.CREATED)
    Governance.Change submit(@RequestBody Governance.Submit request) {
        Access.require("ADMIN", "DESIGNER");
        return governance.submit(Access.user(), request);
    }

    @GetMapping("/governance/changes")
    List<Governance.Change> changes() {
        return governance.changes(Access.user());
    }

    @GetMapping("/governance/changes/{id}")
    Governance.Change change(@PathVariable String id) {
        return governance.change(Access.user(), resourceId(id, "changeId"));
    }

    @PostMapping("/governance/changes/{id}/decisions")
    Governance.Change decide(@PathVariable String id, @RequestBody Governance.Decide request) {
        Access.require("REVIEWER");
        return governance.decide(Access.user(), resourceId(id, "changeId"), request);
    }

    @PostMapping("/governance/changes/{id}/submissions")
    @ResponseStatus(HttpStatus.CREATED)
    Governance.Change submitAgain(@PathVariable String id, @RequestBody Governance.Submit request) {
        Access.require("ADMIN", "DESIGNER");
        return governance.submitAgain(Access.user(), resourceId(id, "changeId"), request);
    }

    @PostMapping("/governance/changes/{id}/retry")
    Governance.Change retry(@PathVariable String id) {
        return governance.retry(Access.user(), resourceId(id, "changeId"));
    }

    @GetMapping("/governance/baselines")
    List<Releases.Baseline> baselines() {
        return releases.baselines(Access.user().orgId());
    }

    @GetMapping("/governance/baselines/{id}")
    Releases.Baseline baseline(@PathVariable String id) {
        return releases.baseline(Access.user().orgId(), resourceId(id, "baselineId"));
    }

    @GetMapping("/governance/audit")
    List<CoreData.Audit> governanceAudit() {
        return data.audit(Access.user(), false);
    }

    @GetMapping("/simulation/runs")
    List<Simulation.Run> simulationRuns() {
        return simulation.runs(Access.user().orgId());
    }

    @PostMapping("/simulation/runs")
    @ResponseStatus(HttpStatus.CREATED)
    Simulation.Run runSimulation(@RequestBody Simulation.Request request) {
        Access.require("ADMIN", "DESIGNER", "REVIEWER");
        return simulation.run(Access.user(), request);
    }

    @GetMapping("/simulation/runs/{id}")
    Simulation.Run simulationRun(@PathVariable String id) {
        return simulation.run(Access.user().orgId(), resourceId(id, "runId"));
    }

    @GetMapping({"/workbench/overview", "/reporting/summary"})
    Reports.Overview overview() {
        return reports.overview(Access.user());
    }

    @GetMapping("/workbench/approvals")
    List<Reports.ApprovalItem> approvals() {
        return reports.approvals(Access.user());
    }

    @GetMapping("/reporting/exports")
    ResponseEntity<byte[]> export(@RequestParam String kind) {
        var report = reports.export(Access.user(), kind);
        data.audit(Access.user(), "REPORT_EXPORTED", "REPORT", CoreData.id(), java.util.Map.of("kind", report.kind()));
        return ResponseEntity.ok().contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("eam-" + report.kind() + ".csv").build().toString())
                .body(report.csv().getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping("/admin/audit")
    List<CoreData.Audit> adminAudit() {
        Access.require("ADMIN");
        return data.audit(Access.user(), true);
    }

    @GetMapping("/admin/jobs")
    List<Releases.Job> jobs() {
        Access.require("ADMIN");
        return releases.jobs(Access.user().orgId());
    }
}
