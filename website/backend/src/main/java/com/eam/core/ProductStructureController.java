package com.eam.core;

import com.eam.security.Access;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class ProductStructureController {
    private final ProductStructureService productStructure;

    ProductStructureController(ProductStructureService productStructure) {
        this.productStructure = productStructure;
    }

    @GetMapping("/modeling/product-structure")
    ProductStructureService.View structure(@RequestParam(required = false) String baselineId) {
        return productStructure.structure(Access.user(), baselineId);
    }

    @PutMapping("/modeling/drafts/{draftId}/product-composition")
    Modeling.Draft composition(@PathVariable String draftId,
                               @RequestBody ProductStructureService.CompositionRequest request) {
        Access.require("ADMIN", "DESIGNER");
        return productStructure.updateComposition(Access.user(), CoreData.resourceId(draftId, "draftId"), request);
    }

    @PutMapping("/modeling/drafts/{draftId}/component-conditions")
    Modeling.Draft componentConditions(@PathVariable String draftId,
                                       @RequestBody ProductStructureService.ComponentConditionsRequest request) {
        Access.require("ADMIN", "DESIGNER");
        return productStructure.updateComponentConditions(Access.user(), CoreData.resourceId(draftId, "draftId"), request);
    }

    @PostMapping("/admin/product-structure/bootstrap")
    ProductStructureService.BootstrapResult bootstrap(@RequestParam(defaultValue = "true") boolean dryRun) {
        Access.require("ADMIN");
        return productStructure.bootstrap(Access.user(), dryRun);
    }
}
