package com.eam.catalog;

import static com.eam.catalog.CatalogDefinitions.*;
import static com.eam.catalog.CatalogStore.string;
import static com.eam.catalog.CatalogValidation.*;

import com.eam.catalog.CatalogStore.Stored;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;

@Component
class CatalogWorkflow {
    private static final List<String> ASSET_FIELDS = List.of("assetId", "applicationId", "componentAssetId",
            "dataAssetId", "interfaceId", "targetAssetId", "processAssetId", "replacementAssetId");

    private final CatalogStore store;

    CatalogWorkflow(CatalogStore store) {
        this.store = store;
    }

    void validateProjectData(ObjectNode data) {
        fields(data, PROJECT_FIELDS, "data");
        if (data.has("sourceSystem") != data.has("sourceId")) {
            throw invalid("sourceSystem and sourceId must be supplied together");
        }
        if (data.has("sourceSystem") && data.get("sourceSystem").textValue().length() > 64) {
            throw invalid("sourceSystem must be at most 64 characters");
        }
        orderedDates(data, "plannedStart", "plannedEnd");
    }

    void validateOperationData(String orgId, Definition definition, ObjectNode data) {
        fields(data, definition.fields(), "data");
        for (String field : ASSET_FIELDS) {
            if (data.has(field) && !store.assetExists(orgId, string(data, field))) {
                throw missing("Referenced asset not found");
            }
        }
        if (data.has("baselineIds")) {
            nonEmpty(data, "baselineIds");
            for (JsonNode baseline : data.get("baselineIds")) {
                if (!store.baselineExists(orgId, baseline.textValue())) {
                    throw missing("Referenced baseline not found");
                }
            }
        }
        for (String key : List.of("criteria", "assetTypes", "metricCodes")) {
            if (data.has(key)) {
                nonEmpty(data, key);
            }
        }
        switch (definition.collection()) {
            case "business-scenarios" -> store.get(orgId, "business-templates", string(data, "templateId"), false);
            case "tech-costs" -> {
                orderedDates(data, "periodStart", "periodEnd");
                int currencyScale = Currency.getInstance(string(data, "currency")).getDefaultFractionDigits();
                if (currencyScale < 0 || data.get("amount").decimalValue().stripTrailingZeros().scale() > currencyScale) {
                    throw invalid("Amount has too many decimal places for the currency");
                }
            }
            case "cross-border" -> {
                if (string(data, "sourceRegion").strip().equalsIgnoreCase(string(data, "destinationRegion").strip())) {
                    throw invalid("Source and destination regions must differ");
                }
            }
            case "admin-config" -> {
                int maximum = switch (string(data, "settingKey")) {
                    case "reviewReminderDays" -> 365;
                    case "notificationBatchSize" -> 1000;
                    default -> 3650;
                };
                if (data.get("value").intValue() > maximum) {
                    throw invalid("Configured value exceeds the upper limit for this setting");
                }
            }
            case "compliance-runs" -> {
                String scope = string(data, "scope");
                if (data.has("projectId") != "PROJECT".equals(scope) || data.has("domain") != "DOMAIN".equals(scope)) {
                    throw invalid("Supply projectId for PROJECT scope or domain for DOMAIN scope");
                }
            }
            case CLOSEOUTS -> validateCloseoutVersions(orgId, data);
            case RETIREMENTS -> {
                if (string(data, "assetId").equals(string(data, "replacementAssetId"))) {
                    throw invalid("The replacement must be a different asset");
                }
            }
            default -> { }
        }
    }

    Stored lockProject(String orgId, String projectId) {
        return projectId == null ? null : store.get(orgId, PROJECTS, projectId, true);
    }

    Stored lockRisk(String orgId, String riskId) {
        return riskId == null ? null : store.get(orgId, RISKS, riskId, true);
    }

    void requireOpenRisk(Stored risk) {
        if (risk != null && "CLOSED".equals(risk.item().status())) {
            throw conflict("The linked risk is closed");
        }
    }

    void operationAction(String collection, Stored current, Stored project, String action, Instant now) {
        ObjectNode data = current.item().data();
        switch (collection) {
            case "business-scenarios" -> {
                if ("publish".equals(action) && !"PUBLISHED".equals(store.get(current.orgId(), "business-templates",
                        string(data, "templateId"), true).item().status())) {
                    throw conflict("The scenario requires a published business template");
                }
            }
            case GATES -> {
                if (List.of("submit", "approve").contains(action)) {
                    validateGateMaterials(data, now);
                    if (List.of("PAUSED", "CLOSED", "TERMINATED").contains(project.item().status())) {
                        throw conflict("The project must be active for gate review");
                    }
                }
                if ("approve".equals(action)) {
                    requireUnblocked(project);
                    if ("GO_LIVE".equals(string(data, "gateType"))) {
                        requireCurrentBaseline(current.orgId(), data);
                    }
                }
            }
            case CLOSEOUTS -> {
                if (List.of("submit", "approve").contains(action)
                        && !List.of("LIVE", "CLOSEOUT_REVIEW").contains(project.item().status())) {
                    throw conflict("The project must be live for closeout review");
                }
                if ("approve".equals(action)) {
                    requireUnblocked(project);
                }
            }
            case "cross-border" -> {
                if ("approve".equals(action)) {
                    requireUnexpired(data, now);
                }
                if ("expire".equals(action) && expiry(data).isAfter(now)) {
                    throw conflict("This record has not expired");
                }
            }
            case "admin-notifications" -> {
                if ("queue".equals(action) && data.has("expiresAt")) {
                    requireUnexpired(data, now);
                }
            }
            case RISKS -> {
                if ("close".equals(action) && store.hasOpenRemediations(current.orgId(), current.item().id())) {
                    throw conflict("Close all linked remediations before closing the risk");
                }
            }
            case RETIREMENTS -> {
                if (List.of("submit", "approve", "confirm_execution").contains(action)) {
                    String baselineId = store.lockPublishedBaseline(current.orgId());
                    if (store.hasPublishedDependencies(current.orgId(), baselineId, string(data, "assetId"))) {
                        var refs = store.publishedDependents(current.orgId(), baselineId, string(data, "assetId"));
                        throw conflict("The asset is still referenced in the current baseline: "
                                + String.join("；", refs.stream().limit(10).toList())
                                + (refs.size() > 10 ? " 等 " + refs.size() + " 项引用" : ""));
                    }
                }
                if ("confirm_execution".equals(action)
                        && LocalDate.parse(string(data, "effectiveDate")).isAfter(now.atOffset(ZoneOffset.UTC).toLocalDate())) {
                    throw conflict("The retirement date has not arrived");
                }
            }
            default -> { }
        }
    }

    String projectAction(Stored project, Action rule, ObjectNode evidence, ObjectNode data, Instant now) {
        String status = rule.to();
        switch (rule.action()) {
            case "submit_pre_review" -> saveSubmission(project, evidence, data, "gateId", GATES, "PRE_REVIEW");
            case "submit_go_live" -> saveSubmission(project, evidence, data, "gateId", GATES, "GO_LIVE");
            case "submit_closeout" -> saveSubmission(project, evidence, data, "closeoutId", CLOSEOUTS, null);
            case "return_pre_review", "return_go_live", "return_closeout", "reopen_pre_review", "reopen_go_live" ->
                    data.remove(List.of("pendingEvidenceId", "approvedEvidenceId", "approvedEvidenceRevision"));
            case "approve_pre_review" -> approveProjectEvidence(project, evidence, data, "gateId", GATES, "PRE_REVIEW", now);
            case "approve_go_live" -> approveProjectEvidence(project, evidence, data, "gateId", GATES, "GO_LIVE", now);
            case "start_implementation" -> consumeGate(project, data, "PRE_REVIEW", now);
            case "go_live" -> consumeGate(project, data, "GO_LIVE", now);
            case "closeout" -> approveProjectEvidence(project, evidence, data, "closeoutId", CLOSEOUTS, null, now);
            case "pause" -> data.put("pausedFrom", project.item().status());
            case "resume" -> status = data.remove("pausedFrom").textValue();
            case "terminate" -> data.remove("pausedFrom");
            default -> throw new IllegalStateException("Unhandled project action " + rule.action());
        }
        return status;
    }

    private void saveSubmission(Stored project, ObjectNode evidence, ObjectNode data, String key, String collection, String type) {
        data.remove("pendingEvidenceId");
        if (evidence.has(key)) {
            var submitted = linkedEvidence(project, collection, string(evidence, key), type);
            if ("REVOKED".equals(submitted.item().status())) {
                throw conflict("Submitted evidence has been revoked");
            }
            data.put("pendingEvidenceId", submitted.item().id());
        }
    }

    private void approveProjectEvidence(Stored project, ObjectNode evidence, ObjectNode data,
                                        String key, String collection, String type, Instant now) {
        String id = string(evidence, key);
        if (data.has("pendingEvidenceId") && !id.equals(string(data, "pendingEvidenceId"))) {
            throw conflict("Evidence must match the submitted record");
        }
        var approved = linkedEvidence(project, collection, id, type);
        verifyApproval(project, approved, type, now);
        data.remove("pendingEvidenceId");
        if (GATES.equals(collection)) {
            data.put("approvedEvidenceId", id);
            data.put("approvedEvidenceRevision", approved.item().revision());
        } else {
            data.put("closeoutId", id);
            data.put("closeoutRevision", approved.item().revision());
        }
    }

    private void consumeGate(Stored project, ObjectNode data, String type, Instant now) {
        var approved = linkedEvidence(project, GATES, string(data, "approvedEvidenceId"), type);
        if (data.path("approvedEvidenceRevision").asLong(-1) != approved.item().revision()) {
            throw conflict("The approved gate revision has changed");
        }
        verifyApproval(project, approved, type, now);
        data.put("PRE_REVIEW".equals(type) ? "preReviewGateId" : "goLiveGateId", approved.item().id());
        data.remove(List.of("approvedEvidenceId", "approvedEvidenceRevision"));
    }

    private Stored linkedEvidence(Stored project, String collection, String id, String gateType) {
        if (id == null) {
            throw conflict("An approved evidence record is required");
        }
        Stored evidence = store.get(project.orgId(), collection, id, false);
        if (!project.item().id().equals(evidence.projectId())
                || (gateType != null && !gateType.equals(string(evidence.item().data(), "gateType")))) {
            throw invalid("Evidence must belong to this project and stage");
        }
        return evidence;
    }

    private void verifyApproval(Stored project, Stored evidence, String gateType, Instant now) {
        if (!"APPROVED".equals(evidence.item().status())) {
            throw conflict("Evidence must be approved before advancing the project");
        }
        requireUnblocked(project);
        if (gateType != null) {
            requireUnexpired(evidence.item().data(), now);
        }
        if ("GO_LIVE".equals(gateType)) {
            requireCurrentBaseline(project.orgId(), evidence.item().data());
        }
    }

    private void requireUnblocked(Stored project) {
        if (store.hasBlockingRisks(project.orgId(), project.item().id())) {
            throw conflict("Unresolved high or critical risks block this project stage");
        }
    }

    private void requireCurrentBaseline(String orgId, JsonNode data) {
        String current = store.lockPublishedBaseline(orgId);
        for (JsonNode baseline : data.path("baselineIds")) {
            if (Objects.equals(current, baseline.textValue())) {
                return;
            }
        }
        throw conflict("The approved go-live evidence must include the current published baseline");
    }

    private void validateGateMaterials(ObjectNode data, Instant now) {
        requireUnexpired(data, now);
        if ("PRE_REVIEW".equals(string(data, "gateType"))) {
            requireFields(data, "planVersionId", "attachmentVersionIds");
            nonEmpty(data, "attachmentVersionIds");
        } else {
            requireFields(data, "baselineIds", "deploymentScope", "architectureDiagramId", "designDocumentId", "operationsManualId");
        }
    }

    private void validateCloseoutVersions(String orgId, ObjectNode data) {
        nonEmpty(data, "assetVersionIds");
        for (JsonNode ref : data.get("assetVersionIds")) {
            String[] parts = ref.textValue().split(":", -1);
            if (parts.length != 2 || !parts[1].matches("[1-9][0-9]{0,9}")) {
                throw invalid("assetVersionIds must use the format <asset UUID>:<version number>");
            }
            String assetId = id(data.textNode(parts[0]), "assetVersionIds asset identifier");
            int version;
            try {
                version = Integer.parseInt(parts[1]);
            } catch (NumberFormatException ex) {
                throw invalid("Asset version number is out of range");
            }
            boolean found = false;
            for (JsonNode baseline : data.get("baselineIds")) {
                if (store.baselineContains(orgId, baseline.textValue(), assetId, version)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                throw invalid("Each closeout asset version must be present in a supplied baseline");
            }
        }
    }

    private static void requireFields(ObjectNode data, String... fields) {
        for (String field : fields) {
            if (!data.has(field)) {
                throw invalid("Missing required evidence material " + field);
            }
        }
    }

    private static void requireUnexpired(ObjectNode data, Instant now) {
        if (!expiry(data).isAfter(now)) {
            throw conflict("Evidence has expired");
        }
    }

    private static Instant expiry(ObjectNode data) {
        return Instant.parse(string(data, "expiresAt"));
    }

    private static void orderedDates(ObjectNode data, String start, String end) {
        if (data.has(start) && data.has(end) && LocalDate.parse(string(data, start)).isAfter(LocalDate.parse(string(data, end)))) {
            throw invalid(end + " must be on or after " + start);
        }
    }
}
