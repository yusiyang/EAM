package com.eam.core;

import com.eam.security.Access;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/modeling")
class RelationController {
    private final RelationTypes types;
    private final RelationService relations;
    private final Modeling modeling;

    RelationController(RelationTypes types, RelationService relations, Modeling modeling) {
        this.types = types;
        this.relations = relations;
        this.modeling = modeling;
    }

    @GetMapping("/relation-types")
    List<RelationTypes.Type> relationTypes() {
        return types.catalog();
    }

    @GetMapping("/relations/query")
    RelationService.RelationQuery query(@RequestParam(required = false) String assetId,
                                        @RequestParam(required = false) String baselineId,
                                        @RequestParam(required = false) String direction,
                                        @RequestParam(required = false) String type,
                                        @RequestParam(required = false) Integer page,
                                        @RequestParam(required = false) Integer pageSize) {
        return relations.query(Access.user(), assetId, baselineId, direction, type, page, pageSize);
    }

    @GetMapping("/relation-candidates")
    List<RelationService.Candidate> candidates(@RequestParam String sourceId,
                                                @RequestParam String type,
                                                @RequestParam(required = false) String side,
                                                @RequestParam(required = false) String keyword,
                                                @RequestParam(required = false) Integer limit) {
        return relations.candidates(Access.user(), sourceId, side, type, keyword, limit);
    }

    @PostMapping("/relations/changes")
    RelationService.ChangeResult change(@RequestBody RelationService.ChangeRequest request) {
        Access.require("ADMIN", "DESIGNER");
        return relations.change(Access.user(), request);
    }

    @PostMapping("/assets/{id}/working-draft")
    Modeling.WorkingDraft workingDraft(@PathVariable String id) {
        Access.require("ADMIN", "DESIGNER");
        return modeling.workingDraft(Access.user(), CoreData.resourceId(id, "assetId"));
    }
}
