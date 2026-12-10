package com.eam.catalog;

import static com.eam.catalog.CatalogDefinitions.*;
import static com.eam.catalog.CatalogStore.string;
import static com.eam.catalog.CatalogValidation.*;

import com.eam.catalog.CatalogStore.Audit;
import com.eam.catalog.CatalogStore.Item;
import com.eam.catalog.CatalogStore.Job;
import com.eam.catalog.CatalogStore.Stored;
import com.eam.security.Access;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class CatalogService {
    private static final Set<String> CREATE = Set.of("code", "name", "description", "data");
    private static final Set<String> PROJECT_CREATE = Set.of("code", "name", "description", "data", "sourceSystem", "sourceId");
    private static final Set<String> PATCH = Set.of("code", "name", "description", "data", "revision");
    private static final Set<String> PROJECT_PATCH = Set.of("code", "name", "description", "data", "revision", "sourceSystem", "sourceId");
    private static final Set<String> ACTION = Set.of("action", "comment", "evidence", "revision");

    private final CatalogStore store;
    private final CatalogWorkflow workflow;

    CatalogService(CatalogStore store, CatalogWorkflow workflow) {
        this.store = store;
        this.workflow = workflow;
    }

    List<Definition> catalog() {
        Access.user();
        return CatalogDefinitions.catalog();
    }

    List<Item> list(Definition definition, int limit, int offset) {
        return store.list(readOrg(definition), definition.collection(), limit, offset);
    }

    Item item(Definition definition, String id) {
        return store.get(readOrg(definition), definition.collection(), recordId(id), false).item();
    }

    List<Audit> audit(Definition definition, String id, int limit, int offset) {
        String orgId = readOrg(definition);
        store.get(orgId, definition.collection(), recordId(id), false);
        return store.audit(orgId, definition.collection(), id, limit, offset);
    }

    List<Job> jobs(String id, int limit, int offset) {
        String orgId = Access.user().orgId();
        store.get(orgId, SCHEDULES, recordId(id), false);
        return store.jobs(orgId, id, limit, offset);
    }

    @Transactional
    public Item create(Definition definition, JsonNode body) {
        requireRoles(definition.writeRoles());
        var actor = Access.user();
        String orgId = actor.orgId();
        boolean project = definition == PROJECT;
        var request = object(body, "request");
        keys(request, project ? PROJECT_CREATE : CREATE, "request");
        String code = code(request.get("code"));
        String name = text(request.get("name"), "name", 200, false);
        String description = request.has("description") ? text(request.get("description"), "description", 4000, true) : "";
        var data = changes(request, definition, empty());
        String projectId = null;
        String riskId = null;
        if (project) {
            workflow.validateProjectData(data);
        } else {
            workflow.validateOperationData(orgId, definition, data);
            projectId = string(data, "projectId");
            riskId = string(data, "riskId");
            if (riskId != null) {
                projectId = store.get(orgId, RISKS, riskId, false).projectId();
            }
            workflow.lockProject(orgId, projectId);
            workflow.requireOpenRisk(workflow.lockRisk(orgId, riskId));
        }
        Instant now = now();
        var item = new Item(UUID.randomUUID().toString(), code, name, definition.initialStatus(), description, data, 1, now);
        store.insert(definition.collection(), new Stored(item, orgId, projectId, riskId, null));
        store.audit(orgId, definition.collection(), actor, "create", "", null, null, item, now);
        return item;
    }

    @Transactional
    public Item patch(Definition definition, String id, JsonNode body) {
        requireRoles(definition.writeRoles());
        var actor = Access.user();
        var request = object(body, "request");
        boolean project = definition == PROJECT;
        keys(request, project ? PROJECT_PATCH : PATCH, "request");
        String collection = definition.collection();
        var mutation = lockMutation(actor.orgId(), collection, recordId(id));
        var current = mutation.record();
        Item before = current.item();
        checkRevision(request.get("revision"), before.revision(), true);
        if (!definition.editableStatuses().contains(before.status())) {
            throw conflict("Record cannot be edited in status " + before.status());
        }
        if (request.has("code") && !before.code().equals(code(request.get("code")))) {
            throw invalid("code is immutable");
        }
        if (!request.has("data") && !request.has("sourceSystem") && !request.has("sourceId")
                && !request.has("name") && !request.has("description")) {
            throw invalid("Supply a field to update");
        }
        var data = changes(request, definition, before.data().deepCopy());
        String name = request.has("name") ? text(request.get("name"), "name", 200, false) : before.name();
        String description = request.has("description") ? text(request.get("description"), "description", 4000, true) : before.description();
        if (project) {
            workflow.validateProjectData(data);
        } else {
            for (String field : List.of("projectId", "riskId", "gateType")) {
                if (!Objects.equals(before.data().get(field), data.get(field))) {
                    throw invalid("data." + field + " is immutable");
                }
            }
            workflow.requireOpenRisk(mutation.risk());
            workflow.validateOperationData(actor.orgId(), definition, data);
        }
        var item = new Item(id, before.code(), name, before.status(), description, data, before.revision() + 1, now());
        store.update(collection, updated(current, item, current.nextRunAt()), before.revision());
        store.audit(actor.orgId(), collection, actor, "patch", "", null, before, item, item.updatedAt());
        return item;
    }

    @Transactional
    public Item action(Definition definition, String id, JsonNode body, String idempotencyKey) {
        var actor = Access.user();
        var request = object(body, "request");
        keys(request, ACTION, "request");
        String action = text(request.get("action"), "action", 48, false).toLowerCase(Locale.ROOT).replace('-', '_');
        var rule = definition.action(action);
        requireRoles(rule.roles());
        boolean needsComment = action.startsWith("return") || action.startsWith("reopen")
                || List.of("cancel", "terminate", "revoke", "fail").contains(action);
        String comment = text(request.get("comment"), "comment", 2000, !needsComment);
        var evidence = evidence(request.get("evidence"), rule);
        fields(evidence, rule.evidence(), "evidence");
        String collection = definition.collection();
        var mutation = lockMutation(actor.orgId(), collection, recordId(id));
        var current = mutation.record();
        Item before = current.item();
        String dispatchKey = null;
        if (SCHEDULES.equals(collection) && "dispatch".equals(action)) {
            dispatchKey = dispatchKey(idempotencyKey, evidence);
            if (store.findJob(current, "MANUAL", dispatchKey, comment) != null) {
                return before;
            }
        }
        checkRevision(request.get("revision"), before.revision(), false);
        if (!rule.from().contains(before.status())) {
            throw conflict("Action " + action + " is unavailable in status " + before.status());
        }
        Instant now = now();
        if (dispatchKey != null) {
            var job = store.enqueue(current, "MANUAL", dispatchKey, comment, now, now);
            store.audit(actor.orgId(), collection, actor, action, comment, jobEvidence(job), before, before, now);
            return before;
        }
        var data = before.data().deepCopy();
        String status = rule.to();
        if (definition == PROJECT) {
            status = workflow.projectAction(current, rule, evidence, data, now);
        } else {
            workflow.requireOpenRisk(mutation.risk());
            workflow.operationAction(collection, current, mutation.project(), action, now);
        }
        Instant nextRun = current.nextRunAt();
        if (SCHEDULES.equals(collection)) {
            nextRun = "enable".equals(action) ? nextRun(data, now) : null;
            if ("enable".equals(action) && nextRun == null) {
                throw invalid("The cron expression has no future occurrence");
            }
        }
        var item = new Item(id, before.code(), before.name(), status, before.description(), data, before.revision() + 1, now);
        store.update(collection, updated(current, item, nextRun), before.revision());
        store.audit(actor.orgId(), collection, actor, action, comment, evidence.isEmpty() ? null : evidence, before, item, now);
        return item;
    }

    @Transactional
    public void enqueueDue(String orgId, String id, Instant cutoff) {
        var current = store.get(orgId, SCHEDULES, id, true);
        Instant due = current.nextRunAt();
        if (!"ENABLED".equals(current.item().status()) || due == null || due.isAfter(cutoff)) {
            return;
        }
        String key = due.toString();
        String comment = "Enqueued by the report scheduler";
        if (store.findJob(current, "SCHEDULED", key, comment) == null) {
            var job = store.enqueue(current, "SCHEDULED", key, comment, due, cutoff);
            store.audit(orgId, SCHEDULES, null, "dispatch_scheduled", comment, jobEvidence(job), current.item(), current.item(), cutoff);
        }
        store.advanceSchedule(current, nextRun(current.item().data(), due));
    }

    private Mutation lockMutation(String orgId, String collection, String id) {
        if (PROJECTS.equals(collection)) {
            return new Mutation(store.get(orgId, collection, id, true), null, null);
        }
        var current = store.get(orgId, collection, id, false);
        // Serialize gate and risk decisions with project transitions, and remediation changes with risk closure.
        var project = workflow.lockProject(orgId, current.projectId());
        var risk = workflow.lockRisk(orgId, current.riskId());
        return new Mutation(store.get(orgId, collection, id, true), project, risk);
    }

    private static ObjectNode changes(ObjectNode request, Definition definition, ObjectNode data) {
        var changes = request.has("data") ? object(request.get("data"), "data").deepCopy() : empty();
        if (definition == PROJECT) {
            for (String field : List.of("sourceSystem", "sourceId")) {
                if (request.has(field)) {
                    if (changes.has(field)) {
                        throw invalid("Supply " + field + " once");
                    }
                    changes.set(field, request.get(field));
                }
            }
        }
        changes.properties().forEach(entry -> {
            String key = entry.getKey();
            if (definition.fields().stream().noneMatch(field -> field.name().equals(key))) {
                throw invalid("Unknown field data." + key);
            }
            if (entry.getValue().isNull()) {
                data.remove(key);
            } else {
                data.set(key, entry.getValue());
            }
        });
        return data;
    }

    private static ObjectNode evidence(JsonNode evidence, Action action) {
        if (evidence == null || evidence.isNull()) {
            return empty();
        }
        if (evidence.isTextual() && action.evidence().size() == 1) {
            return empty().set(action.evidence().getFirst().name(), evidence);
        }
        return object(evidence, "evidence");
    }

    private static Instant nextRun(ObjectNode data, Instant after) {
        var cron = CronExpression.parse(string(data, "cron"));
        var next = cron.next(after.atZone(ZoneId.of(string(data, "timeZone"))));
        return next == null ? null : next.toInstant();
    }

    private static ObjectNode jobEvidence(Job job) {
        return empty().put("jobId", job.id()).put("dispatchKey", job.dispatchKey()).put("scheduledFor", job.scheduledFor().toString());
    }

    private static String dispatchKey(String header, ObjectNode evidence) {
        String key = string(evidence, "dispatchKey");
        if (header == null) {
            if (key == null) {
                throw invalid("Supply Idempotency-Key or evidence.dispatchKey for report dispatch");
            }
            return key;
        }
        String headerKey = reference(TextNode.valueOf(header), "Idempotency-Key");
        if (key != null && !key.equals(headerKey)) {
            throw invalid("Idempotency-Key and evidence.dispatchKey must match");
        }
        return headerKey;
    }

    private static String readOrg(Definition definition) {
        var actor = Access.user();
        if (definition.collection().startsWith("admin-")) {
            requireRoles(ADMINS);
        }
        return actor.orgId();
    }

    private static void requireRoles(List<String> roles) {
        Access.require(roles.toArray(String[]::new));
    }

    private static Stored updated(Stored record, Item item, Instant nextRunAt) {
        return new Stored(item, record.orgId(), record.projectId(), record.riskId(), nextRunAt);
    }

    private static String recordId(String id) {
        return id(TextNode.valueOf(id), "record identifier");
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private static ObjectNode empty() {
        return JsonNodeFactory.instance.objectNode();
    }

    private record Mutation(Stored record, Stored project, Stored risk) {}
}
