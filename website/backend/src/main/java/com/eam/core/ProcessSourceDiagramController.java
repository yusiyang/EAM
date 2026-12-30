package com.eam.core;

import com.eam.security.Access;
import com.eam.support.AttachmentController;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class ProcessSourceDiagramController {
    private final ProcessSourceDiagramService sources;
    private final AttachmentController attachments;

    ProcessSourceDiagramController(ProcessSourceDiagramService sources, AttachmentController attachments) {
        this.sources = sources;
        this.attachments = attachments;
    }

    @PostMapping("/modeling/assets/{assetId}/source-diagrams")
    @ResponseStatus(HttpStatus.CREATED)
    ProcessSourceDiagramService.SourceDocumentView create(@PathVariable String assetId,
                                                           @RequestBody ProcessSourceDiagramService.SaveRequest request) {
        Access.require("ADMIN", "DESIGNER");
        return sources.create(Access.user(), CoreData.resourceId(assetId, "assetId"), request);
    }

    @PostMapping("/modeling/source-diagrams/{id}/versions")
    ProcessSourceDiagramService.SourceDocumentView addVersion(@PathVariable String id,
                                                              @RequestBody ProcessSourceDiagramService.VersionRequest request) {
        Access.require("ADMIN", "DESIGNER");
        return sources.addVersion(Access.user(), id, request);
    }

    @PatchMapping("/modeling/source-diagrams/{id}")
    ProcessSourceDiagramService.SourceDocumentView title(@PathVariable String id,
                                                         @RequestBody ProcessSourceDiagramService.TitleRequest request) {
        Access.require("ADMIN", "DESIGNER");
        return sources.patchTitle(Access.user(), id, request);
    }

    @DeleteMapping("/modeling/source-diagrams/{id}")
    ProcessSourceDiagramService.SourceDocumentView retire(@PathVariable String id) {
        Access.require("ADMIN", "DESIGNER");
        return sources.retire(Access.user(), id);
    }

    @GetMapping("/modeling/source-diagrams/{id}/versions")
    List<ProcessSourceDiagramService.SourceVersionView> versions(@PathVariable String id) {
        return sources.versions(Access.user(), id);
    }

    @GetMapping("/modeling/source-diagrams/{id}/image")
    ResponseEntity<Resource> image(@PathVariable String id) {
        var actor = Access.user();
        return attachments.downloadInOrganization(actor.orgId(), sources.imageAttachmentId(actor, id));
    }

    @GetMapping("/modeling/process/diagram-summary")
    List<ProcessSourceDiagramService.LedgerRow> summary(@RequestParam(required = false) String keyword,
                                                         @RequestParam(required = false) String status) {
        return sources.ledger(Access.user(), keyword, status);
    }

    @PatchMapping("/modeling/drafts/{id}/flow")
    Modeling.Draft saveFlow(@PathVariable String id, @RequestBody ProcessSourceDiagramService.FlowDraftRequest request) {
        Access.require("ADMIN", "DESIGNER");
        return sources.saveFlowDraft(Access.user(), id, request);
    }
}
