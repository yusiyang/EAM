package com.eam.catalog;

import static com.eam.catalog.CatalogValidation.*;
import static com.eam.catalog.CatalogValidation.Kind.*;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class CatalogDefinitions {
    static final String PROJECTS = "projects";
    static final String GATES = "project-gates";
    static final String CLOSEOUTS = "project-closeouts";
    static final String RISKS = "risks";
    static final String REMEDIATIONS = "remediations";
    static final String SCHEDULES = "report-schedules";
    static final String RETIREMENTS = "retirements";

    static final List<String> EDITORS = List.of("ADMIN", "DESIGNER");
    static final List<String> REVIEWERS = List.of("ADMIN", "REVIEWER");
    static final List<String> ADMINS = List.of("ADMIN");

    record Action(String action, List<String> from, String to, List<String> roles, List<Field> evidence) {}

    record Definition(String collection, String initialStatus, List<String> writeRoles,
                      List<String> editableStatuses, List<Field> fields, List<Action> actions) {
        Action action(String name) {
            return actions.stream().filter(action -> action.action().equals(name)).findFirst()
                    .orElseThrow(() -> invalid("Unknown action for " + collection));
        }
    }

    static final List<Field> PROJECT_FIELDS = List.of(
            optional("sourceSystem", REFERENCE), optional("sourceId", REFERENCE),
            optional("department", TEXT), optional("businessDomain", TEXT), optional("objective", TEXT),
            optional("plannedStart", DATE), optional("plannedEnd", DATE));

    static final Definition PROJECT = new Definition(PROJECTS, "DRAFT", EDITORS, List.of("DRAFT"), PROJECT_FIELDS,
            List.of(
                    action("submit_pre_review", "DRAFT", "PRE_REVIEW", EDITORS, optional("gateId", ID)),
                    action("return_pre_review", "PRE_REVIEW", "DRAFT", REVIEWERS),
                    action("approve_pre_review", "PRE_REVIEW", "PRE_REVIEW_APPROVED", REVIEWERS, field("gateId", ID)),
                    action("reopen_pre_review", "PRE_REVIEW_APPROVED", "DRAFT", EDITORS),
                    action("start_implementation", "PRE_REVIEW_APPROVED", "IMPLEMENTING", EDITORS),
                    action("submit_go_live", "IMPLEMENTING", "GO_LIVE_REVIEW", EDITORS, optional("gateId", ID)),
                    action("return_go_live", "GO_LIVE_REVIEW", "IMPLEMENTING", REVIEWERS),
                    action("approve_go_live", "GO_LIVE_REVIEW", "GO_LIVE_APPROVED", REVIEWERS, field("gateId", ID)),
                    action("reopen_go_live", "GO_LIVE_APPROVED", "IMPLEMENTING", EDITORS),
                    action("go_live", "GO_LIVE_APPROVED", "LIVE", REVIEWERS),
                    action("submit_closeout", "LIVE", "CLOSEOUT_REVIEW", EDITORS, optional("closeoutId", ID)),
                    action("return_closeout", "CLOSEOUT_REVIEW", "LIVE", REVIEWERS),
                    action("closeout", "CLOSEOUT_REVIEW", "CLOSED", REVIEWERS, field("closeoutId", ID)),
                    action("pause", "DRAFT PRE_REVIEW PRE_REVIEW_APPROVED IMPLEMENTING GO_LIVE_REVIEW GO_LIVE_APPROVED LIVE CLOSEOUT_REVIEW",
                            "PAUSED", EDITORS),
                    action("resume", "PAUSED", "PAUSED", EDITORS),
                    action("terminate", "DRAFT PRE_REVIEW PRE_REVIEW_APPROVED IMPLEMENTING GO_LIVE_REVIEW GO_LIVE_APPROVED LIVE CLOSEOUT_REVIEW PAUSED",
                            "TERMINATED", REVIEWERS)));

    private static final Map<String, Definition> COLLECTIONS = definitions();

    static List<Definition> catalog() {
        return List.copyOf(COLLECTIONS.values());
    }

    static Definition get(String collection) {
        var definition = COLLECTIONS.get(collection);
        if (definition == null) {
            throw missing("Unknown operations collection");
        }
        return definition;
    }

    private static Map<String, Definition> definitions() {
        var catalog = new LinkedHashMap<String, Definition>();
        for (var definition : List.of(
                publication("business-templates", EDITORS, REVIEWERS,
                        choice("templateType", "BUSINESS_OBJECT", "PROCESS", "DOMAIN", "ENTITY", "PRODUCT", "MARKET", "CAPABILITY"),
                        field("version", REFERENCE), field("modelRef", REFERENCE), optional("tags", TEXT_LIST)),
                publication("business-scenarios", EDITORS, REVIEWERS,
                        field("businessDomain", TEXT), field("objective", TEXT), field("templateId", ID),
                        optional("processAssetId", ID), optional("participants", TEXT_LIST)),
                execution("business-assessments", field("targetAssetId", ID),
                        choice("assessmentType", "MATURITY", "GAP", "PERFORMANCE"), field("criteria", TEXT_LIST),
                        optional("periodEnd", DATE)),
                delivery("app-migrations", field("applicationId", ID), field("targetEnvironment", TEXT),
                        choice("strategy", "REHOST", "REPLATFORM", "REFACTOR", "REPLACE", "RETIRE"),
                        field("plannedDate", DATE), optional("replacementAssetId", ID), optional("projectId", ID)),
                execution("app-assessments", field("applicationId", ID),
                        choice("assessmentType", "HEALTH", "REDUNDANCY", "MODERNIZATION"), field("criteria", TEXT_LIST),
                        optionalNumber("businessScore", INTEGER, 0, 100), optionalNumber("securityScore", INTEGER, 0, 100),
                        optionalNumber("operationsScore", INTEGER, 0, 100), optionalNumber("coverageScore", INTEGER, 0, 100)),
                publication("data-standards", EDITORS, REVIEWERS,
                        field("standardVersion", REFERENCE), field("businessDefinition", TEXT),
                        choice("dataType", "STRING", "INTEGER", "DECIMAL", "DATE", "TIMESTAMP", "BOOLEAN"),
                        optional("allowedValues", TEXT_LIST)),
                execution("data-quality", field("dataAssetId", ID),
                        choice("dimension", "COMPLETENESS", "ACCURACY", "CONSISTENCY", "TIMELINESS", "UNIQUENESS", "VALIDITY"),
                        field("ruleRef", REFERENCE), number("thresholdPercent", DECIMAL, 0, 100)),
                execution("tech-compatibility", field("componentAssetId", ID), field("targetPlatform", TEXT),
                        field("componentVersion", REFERENCE), field("testPlanRef", REFERENCE)),
                publication("tech-costs", EDITORS, REVIEWERS,
                        field("componentAssetId", ID), number("amount", DECIMAL, 0, 2_000_000_000),
                        field("currency", CURRENCY), choice("costType", "LICENSE", "SUPPORT", "INFRASTRUCTURE", "OPERATIONS"),
                        field("periodStart", DATE), field("periodEnd", DATE)),
                delivery("tech-roadmaps", field("componentAssetId", ID), field("milestone", TEXT),
                        field("targetDate", DATE), optional("targetVersion", REFERENCE), optional("projectId", ID)),
                new Definition("interface-incidents", "OPEN", EDITORS, List.of("OPEN", "INVESTIGATING"), List.of(
                        field("interfaceId", ID), severity(), field("detectedAt", INSTANT),
                        field("symptom", TEXT), optional("incidentRef", REFERENCE)), List.of(
                        action("investigate", "OPEN", "INVESTIGATING", EDITORS),
                        action("resolve", "INVESTIGATING", "RESOLVED", EDITORS, field("resolutionRef", REFERENCE)),
                        action("close", "RESOLVED", "CLOSED", REVIEWERS, field("verificationRef", REFERENCE)),
                        action("reopen", "RESOLVED CLOSED", "OPEN", REVIEWERS))),
                publication("integration-templates", EDITORS, REVIEWERS,
                        choice("protocol", "HTTP", "MESSAGE", "FILE", "DATABASE", "RPC"), field("schemaRef", REFERENCE),
                        field("version", REFERENCE), choice("classification", "PUBLIC", "INTERNAL", "CONFIDENTIAL", "RESTRICTED")),
                new Definition("cross-border", "DRAFT", EDITORS, List.of("DRAFT"), List.of(
                        field("interfaceId", ID), field("sourceRegion", TEXT), field("destinationRegion", TEXT),
                        field("filingRef", REFERENCE), field("encryptionEvidenceRef", REFERENCE), field("expiresAt", INSTANT)),
                        List.of(action("submit", "DRAFT", "IN_REVIEW", EDITORS),
                                action("return", "IN_REVIEW", "DRAFT", REVIEWERS),
                                action("approve", "IN_REVIEW", "APPROVED", REVIEWERS, field("approvalRef", REFERENCE)),
                                action("revoke", "APPROVED", "REVOKED", REVIEWERS),
                                action("expire", "APPROVED", "EXPIRED", REVIEWERS))),
                new Definition(SCHEDULES, "DRAFT", EDITORS, List.of("DRAFT", "PAUSED"), List.of(
                        choice("reportType", "ASSET_INVENTORY", "CHANGE_SUMMARY", "RISK_REGISTER", "PROJECT_STATUS", "INTERFACE_HEALTH"),
                        field("cron", CRON), field("timeZone", ZONE), choice("format", "CSV", "XLSX", "PDF")),
                        List.of(action("enable", "DRAFT PAUSED", "ENABLED", EDITORS),
                                action("pause", "ENABLED", "PAUSED", EDITORS),
                                action("retire", "DRAFT PAUSED", "RETIRED", EDITORS),
                                action("dispatch", "ENABLED", "ENABLED", EDITORS, optional("dispatchKey", REFERENCE)))),
                publication("report-dashboards", EDITORS, REVIEWERS,
                        field("title", TEXT), field("metricCodes", REFERENCES),
                        choice("layout", "SUMMARY", "GRID", "TREND"), optionalNumber("refreshMinutes", INTEGER, 1, 1440)),
                publication("admin-config", ADMINS, ADMINS,
                        choice("settingKey", "reviewReminderDays", "reportRetentionDays", "notificationBatchSize"),
                        number("value", INTEGER, 1, 3650), optional("effectiveAt", INSTANT)),
                new Definition("admin-notifications", "DRAFT", ADMINS, List.of("DRAFT"), List.of(
                        choice("channel", "IN_APP", "EMAIL"), choice("audience", "DESIGNERS", "REVIEWERS", "ALL_ORG"),
                        field("message", TEXT), optional("expiresAt", INSTANT)), List.of(
                        action("queue", "DRAFT", "QUEUED", ADMINS),
                        action("cancel", "DRAFT QUEUED", "CANCELLED", ADMINS))),
                new Definition(GATES, "DRAFT", EDITORS, List.of("DRAFT"), List.of(
                        field("projectId", ID), choice("gateType", "PRE_REVIEW", "GO_LIVE"), field("expiresAt", INSTANT),
                        optional("planVersionId", REFERENCE), optional("attachmentVersionIds", REFERENCES),
                        optional("baselineIds", ID_LIST), optional("deploymentScope", TEXT), optional("architectureDiagramId", REFERENCE),
                        optional("designDocumentId", REFERENCE), optional("operationsManualId", REFERENCE)),
                        List.of(action("submit", "DRAFT", "IN_REVIEW", EDITORS),
                                action("return", "IN_REVIEW", "DRAFT", REVIEWERS),
                                action("approve", "IN_REVIEW", "APPROVED", REVIEWERS, field("approvalRef", REFERENCE)),
                                action("revoke", "APPROVED", "REVOKED", REVIEWERS))),
                new Definition(CLOSEOUTS, "DRAFT", EDITORS, List.of("DRAFT"), List.of(
                        field("projectId", ID), field("topologyId", REFERENCE), field("interfaceDocumentId", REFERENCE),
                        field("implementationPlanId", REFERENCE), field("assetVersionIds", REFERENCES), field("baselineIds", ID_LIST)),
                        List.of(action("submit", "DRAFT", "IN_REVIEW", EDITORS),
                                action("return", "IN_REVIEW", "DRAFT", REVIEWERS),
                                action("approve", "IN_REVIEW", "APPROVED", REVIEWERS, field("acceptanceRef", REFERENCE)),
                                action("revoke", "APPROVED", "REVOKED", REVIEWERS))),
                publication("metamodels", ADMINS, ADMINS,
                        field("modelVersion", REFERENCE), field("assetTypes", REFERENCES),
                        field("relationshipTypes", REFERENCES), field("schemaRef", REFERENCE), field("impactPreviewRef", REFERENCE)),
                execution("simulation-cases", field("baselineIds", ID_LIST), field("scenarioRef", REFERENCE),
                        field("algorithmVersion", REFERENCE), optional("assumptions", TEXT_LIST)),
                execution("compliance-runs", field("baselineIds", ID_LIST), field("ruleSetVersion", REFERENCE),
                        choice("scope", "PROJECT", "DOMAIN", "ORGANIZATION"), optional("projectId", ID), optional("domain", TEXT)),
                new Definition(RISKS, "OPEN", EDITORS, List.of("OPEN", "MITIGATING"), List.of(
                        severity(), choice("riskType", "SECURITY", "COMPLIANCE", "REDUNDANCY", "OBSOLESCENCE", "AVAILABILITY", "OTHER"),
                        field("owner", TEXT), optional("projectId", ID), optional("assetId", ID),
                        optional("sourceRef", REFERENCE), optional("dueDate", DATE)), List.of(
                        action("mitigate", "OPEN", "MITIGATING", EDITORS),
                        action("close", "OPEN MITIGATING", "CLOSED", REVIEWERS, field("verificationRef", REFERENCE)),
                        action("reopen", "CLOSED", "OPEN", REVIEWERS))),
                new Definition(REMEDIATIONS, "OPEN", EDITORS, List.of("OPEN", "IN_PROGRESS"), List.of(
                        field("riskId", ID), field("owner", TEXT), field("correctiveAction", TEXT), field("dueDate", DATE)),
                        List.of(action("start", "OPEN", "IN_PROGRESS", EDITORS),
                                action("submit_verification", "IN_PROGRESS", "PENDING_VERIFICATION", EDITORS, field("resolutionRef", REFERENCE)),
                                action("return", "PENDING_VERIFICATION", "IN_PROGRESS", REVIEWERS),
                                action("close", "PENDING_VERIFICATION", "CLOSED", REVIEWERS, field("verificationRef", REFERENCE)),
                                action("reopen", "CLOSED", "IN_PROGRESS", REVIEWERS))),
                new Definition(RETIREMENTS, "DRAFT", EDITORS, List.of("DRAFT"), List.of(
                        field("assetId", ID), choice("disposition", "IDLE", "DECOMMISSION", "ARCHIVE", "REVOKE"),
                        field("reason", TEXT), field("effectiveDate", DATE), optional("replacementAssetId", ID),
                        optional("projectId", ID)), List.of(
                        action("submit", "DRAFT", "IN_REVIEW", EDITORS, field("dependencyReviewRef", REFERENCE)),
                        action("return", "IN_REVIEW", "DRAFT", REVIEWERS),
                        action("approve", "IN_REVIEW", "APPROVED", REVIEWERS, field("approvalRef", REFERENCE)),
                        action("confirm_execution", "APPROVED", "EXECUTED", REVIEWERS, field("executionRef", REFERENCE)))))) {
            catalog.put(definition.collection(), definition);
        }
        return Collections.unmodifiableMap(catalog);
    }

    private static Definition publication(String collection, List<String> writers, List<String> reviewers, Field... fields) {
        return new Definition(collection, "DRAFT", writers, List.of("DRAFT"), List.of(fields), List.of(
                action("submit", "DRAFT", "IN_REVIEW", writers),
                action("return", "IN_REVIEW", "DRAFT", reviewers),
                action("approve", "IN_REVIEW", "APPROVED", reviewers),
                action("publish", "APPROVED", "PUBLISHED", reviewers),
                action("archive", "PUBLISHED", "ARCHIVED", reviewers)));
    }

    private static Definition execution(String collection, Field... fields) {
        return new Definition(collection, "DRAFT", EDITORS, List.of("DRAFT"), List.of(fields), List.of(
                action("queue", "DRAFT", "QUEUED", EDITORS), action("start", "QUEUED", "RUNNING", EDITORS),
                action("complete", "RUNNING", "COMPLETED", EDITORS, field("resultRef", REFERENCE)),
                action("fail", "RUNNING", "FAILED", EDITORS), action("retry", "FAILED", "QUEUED", EDITORS),
                action("cancel", "DRAFT QUEUED", "CANCELLED", EDITORS)));
    }

    private static Definition delivery(String collection, Field... fields) {
        return new Definition(collection, "PLANNED", EDITORS, List.of("PLANNED"), List.of(fields), List.of(
                action("submit", "PLANNED", "IN_REVIEW", EDITORS), action("return", "IN_REVIEW", "PLANNED", REVIEWERS),
                action("approve", "IN_REVIEW", "APPROVED", REVIEWERS),
                action("start", "APPROVED", "IN_PROGRESS", EDITORS),
                action("complete", "IN_PROGRESS", "COMPLETED", EDITORS, field("resultRef", REFERENCE)),
                action("cancel", "PLANNED APPROVED IN_PROGRESS", "CANCELLED", REVIEWERS)));
    }

    private static Field severity() {
        return choice("severity", "LOW", "MEDIUM", "HIGH", "CRITICAL");
    }

    private static Action action(String name, String from, String to, List<String> roles, Field... evidence) {
        return new Action(name, List.of(from.split(" ")), to, roles, List.of(evidence));
    }

    private CatalogDefinitions() {}
}
