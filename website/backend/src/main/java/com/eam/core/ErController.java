package com.eam.core;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

import com.eam.security.Access;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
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
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/er")
class ErController {
    private final ErImportService imports;
    private final ErService er;

    ErController(ErImportService imports, ErService er) {
        this.imports = imports;
        this.er = er;
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ProblemDetail> errorResponse(ResponseStatusException ex) {
        ProblemDetail problem = ex.getBody();
        problem.setProperty("message", ex.getReason());
        return ResponseEntity.status(ex.getStatusCode()).headers(ex.getHeaders()).body(problem);
    }

    @PostMapping(value = "/imports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<Map<String, Object>> create(@RequestPart("files") MultipartFile[] files,
                                               @RequestParam(required = false) String sourceSet,
                                               @RequestParam(required = false) String packageVersion,
                                               @RequestParam(required = false) String topic,
                                               @RequestParam(required = false) String reason,
                                               @RequestParam(required = false) String baseBaselineId,
                                               @RequestParam(required = false) String mode) {
        Access.require("ADMIN", "DESIGNER");
        Map<String, Object> result = imports.create(Access.user(), files, sourceSet, packageVersion, topic, reason, baseBaselineId, mode);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(result);
    }

    @GetMapping("/imports")
    List<Map<String, Object>> batches(@RequestParam(defaultValue = "50") int limit) {
        return imports.batches(Access.user(), limit);
    }

    @GetMapping("/imports/{id}")
    Map<String, Object> detail(@PathVariable String id) {
        return imports.detail(Access.user(), CoreData.resourceId(id, "batchId"));
    }

    @GetMapping("/imports/{id}/progress")
    Map<String, Object> progress(@PathVariable String id) {
        Map<String, Object> detail = imports.detail(Access.user(), CoreData.resourceId(id, "batchId"));
        Map<String, Object> result = new LinkedHashMap<>();
        for (String key : List.of("id", "state", "phase", "revision", "fileCount", "pageCount", "cardCount", "fieldCount",
                "edgeCount", "issueCount", "errorCount", "publishedBaselineId", "errorMessage", "updatedAt", "roundNumber", "stats")) {
            result.put(key, detail.get(key));
        }
        return result;
    }

    @GetMapping("/imports/{id}/reconciliation")
    Map<String, Object> reconciliation(@PathVariable String id) {
        return imports.reconciliation(Access.user(), CoreData.resourceId(id, "batchId"));
    }

    @GetMapping("/imports/{id}/{collection}")
    List<Map<String, Object>> collection(@PathVariable String id, @PathVariable String collection,
                                         @RequestParam Map<String, String> params) {
        if (List.of("progress", "reconciliation", "decisions", "actions", "reviews").contains(collection)) {
            throw new ResponseStatusException(BAD_REQUEST, "Unsupported GET collection");
        }
        return imports.collection(Access.user(), CoreData.resourceId(id, "batchId"), collection, params);
    }

    @PostMapping("/imports/{id}/decisions")
    Map<String, Object> decide(@PathVariable String id, @RequestBody Map<String, Object> body) {
        Access.require("ADMIN", "DESIGNER");
        return imports.decide(Access.user(), CoreData.resourceId(id, "batchId"), body);
    }

    @PatchMapping("/imports/{id}/candidates/{candidateId}")
    Map<String, Object> patchCandidate(@PathVariable String id, @PathVariable String candidateId,
                                       @RequestBody Map<String, Object> body) {
        Access.require("ADMIN", "DESIGNER");
        return imports.patchDraft(Access.user(), CoreData.resourceId(id, "batchId"), CoreData.resourceId(candidateId, "candidateId"), body);
    }

    @PostMapping("/imports/{id}/actions")
    Map<String, Object> action(@PathVariable String id, @RequestBody Map<String, Object> body) {
        Access.require("ADMIN", "DESIGNER");
        return imports.action(Access.user(), CoreData.resourceId(id, "batchId"), body);
    }

    @PostMapping("/imports/{id}/reviews")
    Map<String, Object> review(@PathVariable String id, @RequestBody Map<String, Object> body,
                               @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        Access.require("REVIEWER");
        return imports.review(Access.user(), CoreData.resourceId(id, "batchId"), body);
    }

    @GetMapping("/imports/{id}/files/{fileId}/download")
    ResponseEntity<Resource> download(@PathVariable String id, @PathVariable String fileId) {
        var download = imports.downloadFile(Access.user(), CoreData.resourceId(id, "batchId"), CoreData.resourceId(fileId, "fileId"));
        Resource resource = new FileSystemResource(download.path());
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(download.fileName(), StandardCharsets.UTF_8).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .contentType(MediaType.APPLICATION_OCTET_STREAM).body(resource);
    }

    // ---------------------------------------------------------------- model queries

    @GetMapping("/diagrams")
    Map<String, Object> diagrams(@RequestParam(required = false) String baselineId, @RequestParam Map<String, String> params) {
        return er.diagrams(Access.user(), baselineId, params);
    }

    @GetMapping("/diagrams/{id}")
    Map<String, Object> diagram(@PathVariable String id, @RequestParam(required = false) String baselineId) {
        return er.diagram(Access.user(), baselineId, CoreData.resourceId(id, "diagramId"));
    }

    @GetMapping("/diagrams/{id}/versions")
    List<Map<String, Object>> versions(@PathVariable String id) {
        return er.versions(Access.user(), CoreData.resourceId(id, "diagramId"));
    }

    @GetMapping("/diagrams/{id}/diff")
    Map<String, Object> diff(@PathVariable String id, @RequestParam(required = false) String fromBaselineId,
                             @RequestParam(required = false) String toBaselineId) {
        return er.diff(Access.user(), CoreData.resourceId(id, "diagramId"), fromBaselineId, toBaselineId);
    }

    @GetMapping("/assets/{id}/occurrences")
    List<Map<String, Object>> occurrences(@PathVariable String id, @RequestParam(required = false) String baselineId) {
        return er.occurrences(Access.user(), CoreData.resourceId(id, "assetId"), baselineId);
    }

    @GetMapping("/attributes")
    Map<String, Object> attributes(@RequestParam(required = false) String baselineId, @RequestParam Map<String, String> params) {
        return er.attributes(Access.user(), baselineId, params);
    }

    @GetMapping("/keys")
    Map<String, Object> keys(@RequestParam(required = false) String baselineId, @RequestParam Map<String, String> params) {
        return er.keys(Access.user(), baselineId, params);
    }

    @GetMapping("/relations")
    Map<String, Object> relations(@RequestParam(required = false) String baselineId, @RequestParam Map<String, String> params) {
        return er.relations(Access.user(), baselineId, params);
    }

    @GetMapping("/mappings")
    Map<String, Object> mappings(@RequestParam(required = false) String baselineId, @RequestParam Map<String, String> params) {
        return er.mappings(Access.user(), baselineId, params);
    }

    @GetMapping("/impact")
    Map<String, Object> impact(@RequestParam String kind, @RequestParam String id,
                               @RequestParam(required = false) String baselineId,
                               @RequestParam(required = false, defaultValue = "BOTH") String direction,
                               @RequestParam(defaultValue = "2") int depth) {
        return er.impact(Access.user(), kind, CoreData.resourceId(id, "id"), baselineId, direction, depth);
    }

    @PostMapping("/drafts")
    @org.springframework.web.bind.annotation.ResponseStatus(HttpStatus.CREATED)
    Map<String, Object> draft(@RequestBody Map<String, Object> body) {
        Access.require("ADMIN", "DESIGNER");
        return imports.createDraft(Access.user(), body);
    }

    @PatchMapping("/drafts/{batchId}")
    Map<String, Object> patchDraft(@PathVariable String batchId, @RequestBody Map<String, Object> body) {
        Access.require("ADMIN", "DESIGNER");
        if (body.get("candidateId") == null) throw new ResponseStatusException(BAD_REQUEST, "candidateId is required");
        return imports.patchDraft(Access.user(), CoreData.resourceId(batchId, "batchId"),
                CoreData.resourceId(String.valueOf(body.get("candidateId")), "candidateId"), body);
    }

    @GetMapping("/diagrams/{id}/export")
    ResponseEntity<byte[]> export(@PathVariable String id, @RequestParam(required = false) String baselineId,
                                  @RequestParam(defaultValue = "drawio") String format) {
        var files = er.export(Access.user(), CoreData.resourceId(id, "diagramId"), baselineId, format);
        Map.Entry<String, byte[]> entry = files.entrySet().iterator().next();
        String name = entry.getKey();
        MediaType type = name.endsWith(".png") ? MediaType.IMAGE_PNG
                : name.endsWith(".svg") ? MediaType.valueOf("image/svg+xml") : MediaType.APPLICATION_XML;
        return ResponseEntity.ok().contentType(type)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(name, StandardCharsets.UTF_8).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store").body(entry.getValue());
    }
}
