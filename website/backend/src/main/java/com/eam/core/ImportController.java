package com.eam.core;

import com.eam.security.Access;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1")
class ImportController {
    private final ImportService imports;

    ImportController(ImportService imports) {
        this.imports = imports;
    }

    @PostMapping(value = "/imports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, Object> create(@RequestPart("files") MultipartFile[] files,
                               @RequestParam(required = false) String sourceSet,
                               @RequestParam(required = false) String packageVersion,
                               @RequestParam(required = false) String mode,
                               @RequestParam(required = false) String topic,
                               @RequestParam(required = false) String reason) {
        Access.require("ADMIN", "DESIGNER");
        return imports.create(Access.user(), files, sourceSet, packageVersion, mode, topic, reason);
    }

    @GetMapping("/imports")
    List<Map<String, Object>> list(@RequestParam(defaultValue = "50") int limit) {
        return imports.batches(Access.user(), limit);
    }

    @GetMapping("/imports/{id}")
    Map<String, Object> detail(@PathVariable String id) {
        return imports.detail(Access.user(), com.eam.core.CoreData.resourceId(id, "batchId"));
    }

    @GetMapping("/imports/{id}/{collection}")
    List<Map<String, Object>> collection(@PathVariable String id, @PathVariable String collection,
                                         @RequestParam Map<String, String> params) {
        return imports.collection(Access.user(), com.eam.core.CoreData.resourceId(id, "batchId"), collection, params);
    }

    @PostMapping("/imports/{id}/decisions")
    Map<String, Object> decide(@PathVariable String id, @RequestBody ImportService.DecisionRequest request) {
        Access.require("ADMIN", "DESIGNER");
        return imports.decide(Access.user(), com.eam.core.CoreData.resourceId(id, "batchId"), request);
    }

    @PatchMapping("/imports/{id}/items/{itemId}")
    Map<String, Object> patchItem(@PathVariable String id, @PathVariable String itemId,
                                  @RequestBody ImportService.PatchItemRequest request) {
        Access.require("ADMIN", "DESIGNER");
        return imports.patchItem(Access.user(), com.eam.core.CoreData.resourceId(id, "batchId"),
                com.eam.core.CoreData.resourceId(itemId, "itemId"), request);
    }

    @PostMapping("/imports/{id}/actions")
    Map<String, Object> action(@PathVariable String id, @RequestBody ImportService.ActionRequest request) {
        Access.require("ADMIN", "DESIGNER");
        return imports.action(Access.user(), com.eam.core.CoreData.resourceId(id, "batchId"), request);
    }

    @PostMapping("/imports/{id}/reviews")
    Map<String, Object> review(@PathVariable String id, @RequestBody ImportService.ReviewRequest request) {
        Access.require("REVIEWER");
        return imports.review(Access.user(), com.eam.core.CoreData.resourceId(id, "batchId"), request);
    }

    @GetMapping("/imports/{id}/files/{fileId}/download")
    ResponseEntity<Resource> download(@PathVariable String id, @PathVariable String fileId) {
        var download = imports.downloadFile(Access.user(), com.eam.core.CoreData.resourceId(id, "batchId"),
                com.eam.core.CoreData.resourceId(fileId, "fileId"));
        Resource resource = new FileSystemResource(download.path());
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(download.fileName(), StandardCharsets.UTF_8).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(resource);
    }

}
