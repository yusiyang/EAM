package com.eam.catalog;

import static com.eam.catalog.CatalogDefinitions.PROJECT;
import static com.eam.catalog.CatalogValidation.invalid;

import com.eam.catalog.CatalogDefinitions.Definition;
import com.eam.catalog.CatalogStore.Audit;
import com.eam.catalog.CatalogStore.Item;
import com.eam.catalog.CatalogStore.Job;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class CatalogController {
    private final CatalogService service;

    private final ProjectDetailsController projectDetails;

    CatalogController(CatalogService service, ProjectDetailsController projectDetails) {
        this.service = service;
        this.projectDetails = projectDetails;
    }

    @GetMapping("/projects")
    List<Item> projects(@RequestParam(defaultValue = "100") int limit, @RequestParam(defaultValue = "0") int offset) {
        page(limit, offset);
        return service.list(PROJECT, limit, offset);
    }

    @PostMapping("/projects")
    ResponseEntity<Item> createProject(@RequestBody JsonNode body) {
        return created("/api/v1/projects/", service.create(PROJECT, body));
    }

    @GetMapping("/projects/{id}")
    Item project(@PathVariable String id) {
        return service.item(PROJECT, id);
    }

    @PatchMapping("/projects/{id}")
    Item patchProject(@PathVariable String id, @RequestBody JsonNode body) {
        return service.patch(PROJECT, id, body);
    }

    @PostMapping("/projects/{id}/actions")
    Item projectAction(@PathVariable String id, @RequestBody JsonNode body) {
        return projectDetails.action(id, CatalogValidation.object(body, "action"));
    }

    @GetMapping("/projects/{id}/audit")
    List<Audit> projectAudit(@PathVariable String id, @RequestParam(defaultValue = "100") int limit,
                             @RequestParam(defaultValue = "0") int offset) {
        page(limit, offset);
        return service.audit(PROJECT, id, limit, offset);
    }

    @GetMapping("/operations/catalog")
    List<Definition> catalog() {
        return service.catalog();
    }

    @GetMapping("/operations/{collection}")
    List<Item> operations(@PathVariable String collection, @RequestParam(defaultValue = "100") int limit,
                          @RequestParam(defaultValue = "0") int offset) {
        page(limit, offset);
        return service.list(CatalogDefinitions.get(collection), limit, offset);
    }

    @PostMapping("/operations/{collection}")
    ResponseEntity<Item> createOperation(@PathVariable String collection, @RequestBody JsonNode body) {
        return created("/api/v1/operations/" + collection + "/", service.create(CatalogDefinitions.get(collection), body));
    }

    @GetMapping("/operations/{collection}/{id}")
    Item operation(@PathVariable String collection, @PathVariable String id) {
        return service.item(CatalogDefinitions.get(collection), id);
    }

    @PatchMapping("/operations/{collection}/{id}")
    Item patchOperation(@PathVariable String collection, @PathVariable String id, @RequestBody JsonNode body) {
        return service.patch(CatalogDefinitions.get(collection), id, body);
    }

    @PostMapping("/operations/{collection}/{id}/actions")
    Item operationAction(@PathVariable String collection, @PathVariable String id, @RequestBody JsonNode body,
                         @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        return service.action(CatalogDefinitions.get(collection), id, body, idempotencyKey);
    }

    @GetMapping("/operations/{collection}/{id}/audit")
    List<Audit> operationAudit(@PathVariable String collection, @PathVariable String id,
                               @RequestParam(defaultValue = "100") int limit, @RequestParam(defaultValue = "0") int offset) {
        page(limit, offset);
        return service.audit(CatalogDefinitions.get(collection), id, limit, offset);
    }

    @GetMapping("/operations/report-schedules/{id}/jobs")
    List<Job> jobs(@PathVariable String id, @RequestParam(defaultValue = "100") int limit,
                   @RequestParam(defaultValue = "0") int offset) {
        page(limit, offset);
        return service.jobs(id, limit, offset);
    }

    private static ResponseEntity<Item> created(String path, Item item) {
        return ResponseEntity.created(URI.create(path + item.id())).body(item);
    }

    private static void page(int limit, int offset) {
        if (limit < 1 || limit > 500 || offset < 0) {
            throw invalid("Use a limit between 1 and 500 and a nonnegative offset");
        }
    }
}
