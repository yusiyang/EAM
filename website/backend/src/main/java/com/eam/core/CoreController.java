package com.eam.core;

import static com.eam.core.CoreData.error;
import static com.eam.core.CoreData.resourceId;

import com.eam.security.Access;
import java.nio.charset.StandardCharsets;
import java.util.List;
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

    CoreController(CoreData data, Modeling modeling, Governance governance, Releases releases, Simulation simulation,
                   Reports reports) {
        this.data = data;
        this.modeling = modeling;
        this.governance = governance;
        this.releases = releases;
        this.simulation = simulation;
        this.reports = reports;
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ProblemDetail> errorResponse(ResponseStatusException ex) {
        var problem = ex.getBody();
        problem.setProperty("message", ex.getReason());
        return ResponseEntity.status(ex.getStatusCode()).headers(ex.getHeaders()).body(problem);
    }

    @GetMapping("/modeling/assets")
    List<CoreData.Asset> assets(@RequestParam(required = false) String domain) {
        return modeling.assets(Access.user().orgId(), domain);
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

    @GetMapping("/modeling/assets/{id}/versions")
    List<CoreData.VersionSummary> assetVersions(@PathVariable String id) {
        return data.versions(Access.user().orgId(), resourceId(id, "assetId"));
    }

    @GetMapping("/modeling/assets/{id}/versions/{version}")
    CoreData.Version assetVersion(@PathVariable String id, @PathVariable int version) {
        return data.version(Access.user().orgId(), resourceId(id, "assetId"), version);
    }

    @GetMapping("/modeling/graph")
    CoreData.Graph graph() {
        String org = Access.user().orgId();
        return data.graph(org, data.baseline(org, false));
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

    @GetMapping("/reporting/exports")
    ResponseEntity<byte[]> export(@RequestParam String kind) {
        var report = reports.export(Access.user(), kind);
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
