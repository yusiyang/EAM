package com.eam.core;

import static com.eam.core.CoreData.*;
import static org.springframework.http.HttpStatus.*;

import com.eam.core.CoreData.Relation;
import com.eam.core.Modeling.DraftRow;
import com.eam.security.Access.CurrentUser;
import com.fasterxml.jackson.databind.JsonNode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class Governance {
    static final String PENDING_REVIEW = "PENDING_REVIEW";
    static final String RETURNED = "RETURNED";
    static final String PENDING_RELEASE = "PENDING_RELEASE";
    static final String RELEASE_FAILED = "RELEASE_FAILED";
    static final String RESUBMISSION_REQUIRED = "RESUBMISSION_REQUIRED";
    static final String RELEASED = "RELEASED";

    private static final Logger log = LoggerFactory.getLogger(Governance.class);
    private static final String CHANGES = """
            SELECT c.*, u.display_name, r.snapshot_json FROM eam_change c
            JOIN eam_user u ON u.id = c.author_id
            JOIN eam_change_round r ON r.org_id = c.org_id AND r.change_id = c.id AND r.round_number = c.current_round
            WHERE c.org_id = ?
            """;
    private final CoreData data;
    private final Modeling modeling;
    private final Simulation simulation;
    private final Releases releases;
    private final TransactionTemplate transaction;

    Governance(CoreData data, Modeling modeling, Simulation simulation, Releases releases, TransactionTemplate transaction) {
        this.data = data;
        this.modeling = modeling;
        this.simulation = simulation;
        this.releases = releases;
        this.transaction = transaction;
    }

    record Submit(String draftId, Integer draftRevision, String reason, String projectId) {}
    record Decide(String decision, String comment, Integer round) {}
    record Snapshot(String assetId, String domain, String type, String code, String name, JsonNode attributes,
                    List<Relation> relations, int version) {}
    record Review(String decision, String comment, String reviewer, String reviewerId, OffsetDateTime decidedAt) {}
    record Round(int round, int draftRevision, String baseBaselineId, Snapshot snapshot, Snapshot previousVersion,
                 JsonNode validation, JsonNode impact, String reason, String projectId, String projectStatus,
                 OffsetDateTime submittedAt, Review review) {}
    record Change(String id, String status, int round, String reason, String draftId, String assetId, String name,
                  String author, String authorId, OffsetDateTime createdAt, String baselineId, String projectId,
                  Integer draftRevision, Snapshot snapshot, Snapshot previousVersion, String baseBaselineId,
                  JsonNode validation, JsonNode impact, Review review, List<Round> rounds) {}
    record ChangeRow(String id, String status, int round, String reason, String draftId, String author, String authorId,
                     OffsetDateTime createdAt, String baselineId, String projectId, Snapshot snapshot) {
        Change view(List<Round> rounds) {
            Round active = rounds.isEmpty() ? null : rounds.get(rounds.size() - 1);
            return new Change(id, status, round, reason, draftId, snapshot.assetId(), snapshot.name(), author, authorId,
                    createdAt, baselineId, projectId, active == null ? null : active.draftRevision(),
                    active == null ? null : active.snapshot(), active == null ? null : active.previousVersion(),
                    active == null ? null : active.baseBaselineId(), active == null ? null : active.validation(),
                    active == null ? null : active.impact(), active == null ? null : active.review(), rounds);
        }
    }

    List<Change> changes(CurrentUser actor) {
        return data.jdbc.query(CHANGES + """
                AND (? = TRUE OR c.author_id = ? OR c.status = 'RELEASED') ORDER BY c.created_at DESC, c.id
                """, this::changeRow, actor.orgId(), canReadAll(actor), actor.id()).stream()
                .map(change -> change.view(List.of())).toList();
    }

    Change change(CurrentUser actor, String id) {
        var change = find(actor.orgId(), id);
        boolean canReadHistory = canReadAll(actor) || actor.id().equals(change.authorId());
        if (!canReadHistory && !RELEASED.equals(change.status())) {
            throw error(NOT_FOUND, "Change not found");
        }
        var history = rounds(actor.orgId(), id);
        return change.view(history.stream()
                .filter(round -> round.round() == change.round() || (canReadHistory && round.round() < change.round()))
                .toList());
    }

    Change submit(CurrentUser actor, Submit request) {
        String draftId = resourceId(request.draftId(), "draftId");
        String projectId = request.projectId() == null ? null : resourceId(request.projectId(), "projectId");
        String reason = text(request.reason(), "reason", 2000);
        String org = actor.orgId();
        String changeId = transaction.execute(status -> {
            String baseline = data.baseline(org, true);
            DraftRow draft = modeling.ownedDraft(actor, draftId);
            var existing = data.jdbc.query(CHANGES + " AND c.draft_id = ?", this::changeRow, org, draftId);
            if (!existing.isEmpty()) {
                var change = existing.get(0);
                var original = rounds(org, change.id()).get(0);
                if (Objects.equals(original.draftRevision(), request.draftRevision())
                        && reason.equals(original.reason()) && Objects.equals(projectId, original.projectId())) {
                    return change.id();
                }
                throw error(CONFLICT, "Draft already has a change. Resubmit from that change");
            }
            Modeling.checkRevision(draft, request.draftRevision());
            if (!Objects.equals(baseline, draft.baseBaselineId())) {
                throw error(CONFLICT, "The reference baseline has changed. Rebase the draft before submitting");
            }
            String id = id();
            data.jdbc.update("""
                    INSERT INTO eam_change (id, org_id, draft_id, author_id, project_id, reason, current_round, status, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, 1, ?, ?)
                    """, id, org, draftId, actor.id(), projectId, reason, PENDING_REVIEW, now());
            freeze(actor, draft, id, 1, reason, baseline, projectId);
            return id;
        });
        return change(actor, changeId);
    }

    Change decide(CurrentUser actor, String id, Decide request) {
        if (!"APPROVE".equals(request.decision()) && !"RETURN".equals(request.decision())) {
            throw error(BAD_REQUEST, "Decision must be APPROVE or RETURN");
        }
        String comment = "APPROVE".equals(request.decision()) && (request.comment() == null || request.comment().isBlank())
                ? "" : text(request.comment(), "comment", 2000);
        String org = actor.orgId();
        Integer publishRound = transaction.execute(status -> {
            data.baseline(org, true);
            var change = find(org, id);
            if (change.authorId().equals(actor.id())) {
                throw error(FORBIDDEN, "A change must be reviewed by someone other than its author");
            }
            if (request.round() != null && request.round() != change.round()) {
                throw error(CONFLICT, "This review round is no longer current");
            }
            var history = rounds(org, id);
            Review prior = history.get(history.size() - 1).review();
            if (prior != null) {
                if (matches(prior, actor, request.decision(), comment)) {
                    return PENDING_RELEASE.equals(change.status()) ? change.round() : null;
                }
                throw error(CONFLICT, "This round already has a recorded decision");
            }
            if (!PENDING_REVIEW.equals(change.status())) {
                throw error(CONFLICT, "Change is not awaiting review");
            }
            if (request.round() == null && history.stream().limit(history.size() - 1L)
                    .anyMatch(round -> matches(round.review(), actor, request.decision(), comment))) {
                throw error(CONFLICT, "This decision matches a prior round. Include the current round to review again");
            }
            data.jdbc.update("""
                    INSERT INTO eam_review (org_id, change_id, round_number, reviewer_id, decision, review_comment, decided_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, org, id, change.round(), actor.id(), request.decision(), comment, now());
            if ("RETURN".equals(request.decision())) {
                setStatus(org, id, RETURNED);
                modeling.setStatus(org, change.draftId(), "DRAFT");
            } else {
                setStatus(org, id, PENDING_RELEASE);
                releases.queue(org, id, change.round());
            }
            data.audit(actor, "CHANGE_" + request.decision(), "CHANGE", id, Map.of("round", change.round(), "comment", comment));
            data.outbox(org, "ReviewDecided", id, change.round(), Map.of("changeId", id, "round", change.round(),
                    "decision", request.decision()));
            return "APPROVE".equals(request.decision()) ? change.round() : null;
        });
        return publishRound == null ? change(actor, id) : publish(actor, id, publishRound);
    }

    Change retry(CurrentUser actor, String id) {
        String org = actor.orgId();
        Integer publishRound = transaction.execute(status -> {
            String baseline = data.baseline(org, true);
            var change = find(org, id);
            if (!actor.id().equals(change.authorId()) && !canReadAll(actor)) {
                throw error(NOT_FOUND, "Change not found");
            }
            return switch (change.status()) {
                case PENDING_RELEASE, RELEASE_FAILED -> change.round();
                case PENDING_REVIEW, RELEASED -> null;
                case RETURNED, RESUBMISSION_REQUIRED -> {
                    requireResubmissionAuthor(actor, change);
                    var draft = modeling.ownedDraft(actor, change.draftId());
                    resubmit(actor, change, draft, baseline, change.reason(), change.projectId());
                    yield null;
                }
                default -> throw error(CONFLICT, "Change cannot be retried in its current state");
            };
        });
        return publishRound == null ? change(actor, id) : publish(actor, id, publishRound);
    }

    Change submitAgain(CurrentUser actor, String id, Submit request) {
        String org = actor.orgId();
        String reason = text(request.reason(), "reason", 2000);
        String projectId = request.projectId() == null ? null : resourceId(request.projectId(), "projectId");
        transaction.executeWithoutResult(status -> {
            String baseline = data.baseline(org, true);
            var change = find(org, id);
            requireResubmissionAuthor(actor, change);
            if (!change.draftId().equals(request.draftId())) {
                throw error(BAD_REQUEST, "The draft does not belong to this change");
            }
            var earlierRounds = rounds(org, id);
            var current = earlierRounds.get(earlierRounds.size() - 1);
            if (change.round() > 1 && Objects.equals(current.draftRevision(), request.draftRevision())
                    && reason.equals(current.reason()) && Objects.equals(projectId, current.projectId())) {
                return;
            }
            if (!RETURNED.equals(change.status()) && !RESUBMISSION_REQUIRED.equals(change.status())) {
                throw error(CONFLICT, "Change is not ready for resubmission");
            }
            var draft = modeling.ownedDraft(actor, change.draftId());
            Modeling.checkRevision(draft, request.draftRevision());
            resubmit(actor, change, draft, baseline, reason, projectId);
        });
        return change(actor, id);
    }

    private void resubmit(CurrentUser actor, ChangeRow change, DraftRow draft, String baseline, String reason, String project) {
        String org = actor.orgId();
        if (draft.baseVersion() != null && draft.baseVersion() != data.currentAsset(org, draft.assetId()).version()) {
            throw error(CONFLICT, "The asset has changed. Compare against the current version and rebase the draft");
        }
        data.jdbc.update("""
                UPDATE eam_draft SET base_baseline_id = ?, revision = revision + 1, updated_at = ?
                WHERE org_id = ? AND id = ?
                """, baseline, now(), org, draft.id());
        int round = change.round() + 1;
        freeze(actor, draft, change.id(), round, reason, baseline, project);
        data.jdbc.update("""
                UPDATE eam_change SET current_round = ?, status = ?, reason = ?, project_id = ? WHERE org_id = ? AND id = ?
                """, round, PENDING_REVIEW, reason, project, org, change.id());
    }

    private static void requireResubmissionAuthor(CurrentUser actor, ChangeRow change) {
        if (!actor.id().equals(change.authorId()) || !canModel(actor)) {
            throw error(FORBIDDEN, "Only the author can resubmit this change");
        }
    }

    private Change publish(CurrentUser actor, String id, int expectedRound) {
        String org = actor.orgId();
        try {
            transaction.executeWithoutResult(status -> {
                String currentBaseline = data.baseline(org, true);
                var change = find(org, id);
                if (change.round() == expectedRound
                        && (PENDING_RELEASE.equals(change.status()) || RELEASE_FAILED.equals(change.status()))) {
                    var priorRounds = rounds(org, id);
                    var round = priorRounds.get(priorRounds.size() - 1);
                    releases.publish(actor, change, round, currentBaseline);
                }
            });
        } catch (DataAccessException | TransactionException ex) {
            log.warn("Publication transaction failed for change {}", id, ex);
            transaction.executeWithoutResult(status -> {
                data.baseline(org, true);
                var change = find(org, id);
                if (change.round() == expectedRound
                        && (PENDING_RELEASE.equals(change.status()) || RELEASE_FAILED.equals(change.status()))) {
                    releases.fail(actor, change);
                }
            });
        }
        return change(actor, id);
    }

    private void freeze(CurrentUser actor, DraftRow draft, String change, int round, String reason, String baseline, String project) {
        String org = actor.orgId();
        String projectStatus = data.projectStatus(org, project);
        if (draft.baseVersion() == null) {
            modeling.requireFreeCode(org, draft.domain(), draft.code());
        }
        data.requireRelationTargets(org, draft.assetId(), draft.relations());
        int next = draft.baseVersion() == null ? 1 : draft.baseVersion() + 1;
        var snapshot = new Snapshot(draft.assetId(), draft.domain(), draft.type(), draft.code(), draft.name(),
                draft.attributes(), draft.relations(), next);
        Snapshot previous = null;
        if (draft.baseVersion() != null) {
            var version = data.version(org, draft.assetId(), draft.baseVersion());
            var asset = version.asset();
            previous = new Snapshot(asset.id(), asset.domain(), asset.type(), asset.code(), asset.name(),
                    asset.attributes(), version.relations(), asset.version());
        }
        var validation = Map.of("status", "PASSED", "policyVersion", "core-structure-v1", "checks",
                List.of("REQUIRED_FIELDS", "TENANT_RELATION_TARGETS", "ASSET_IDENTITY", "PROJECT_REFERENCE"));
        var impact = simulation.compare(org, baseline, draft);
        data.jdbc.update("""
                INSERT INTO eam_change_round (org_id, change_id, round_number, draft_revision, reference_baseline_id,
                    snapshot_json, previous_json, validation_json, impact_json, reason, project_id, project_status, submitted_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, org, change, round, draft.revision(), baseline, data.encode(snapshot),
                previous == null ? null : data.encode(previous), data.encode(validation), data.encode(impact),
                reason, project, projectStatus, now());
        modeling.setStatus(org, draft.id(), "SUBMITTED");
        data.audit(actor, "CHANGE_SUBMITTED", "CHANGE", change, Map.of("round", round, "draftId", draft.id(),
                "draftRevision", draft.revision(), "assetId", draft.assetId()));
        data.outbox(org, "ChangeRoundSubmitted", change, round, Map.of("changeId", change, "round", round, "draftId", draft.id()));
    }

    private void setStatus(String org, String id, String status) {
        data.jdbc.update("UPDATE eam_change SET status = ? WHERE org_id = ? AND id = ?", status, org, id);
    }

    private ChangeRow find(String org, String id) {
        return one(data.jdbc.query(CHANGES + " AND c.id = ?", this::changeRow, org, id), "Change");
    }

    private ChangeRow changeRow(ResultSet rs, int row) throws SQLException {
        return new ChangeRow(rs.getString("id"), rs.getString("status"), rs.getInt("current_round"), rs.getString("reason"),
                rs.getString("draft_id"), rs.getString("display_name"), rs.getString("author_id"),
                rs.getObject("created_at", OffsetDateTime.class), rs.getString("baseline_id"), rs.getString("project_id"),
                data.decode(rs.getString("snapshot_json"), Snapshot.class));
    }

    private List<Round> rounds(String org, String changeId) {
        return data.jdbc.query("""
                SELECT r.*, a.decision, a.review_comment, a.reviewer_id, a.decided_at, u.display_name FROM eam_change_round r
                LEFT JOIN eam_review a ON a.org_id = r.org_id AND a.change_id = r.change_id AND a.round_number = r.round_number
                LEFT JOIN eam_user u ON u.id = a.reviewer_id WHERE r.org_id = ? AND r.change_id = ? ORDER BY r.round_number
                """, (rs, row) -> {
            String previous = rs.getString("previous_json");
            String decision = rs.getString("decision");
            var review = decision == null ? null : new Review(decision, rs.getString("review_comment"), rs.getString("display_name"),
                    rs.getString("reviewer_id"), rs.getObject("decided_at", OffsetDateTime.class));
            return new Round(rs.getInt("round_number"), rs.getInt("draft_revision"), rs.getString("reference_baseline_id"),
                    data.decode(rs.getString("snapshot_json"), Snapshot.class),
                    previous == null ? null : data.decode(previous, Snapshot.class), data.node(rs.getString("validation_json")),
                    data.node(rs.getString("impact_json")), rs.getString("reason"), rs.getString("project_id"),
                    rs.getString("project_status"), rs.getObject("submitted_at", OffsetDateTime.class), review);
        }, org, changeId);
    }

    private static boolean matches(Review review, CurrentUser actor, String decision, String comment) {
        return review != null && actor.id().equals(review.reviewerId()) && decision.equals(review.decision())
                && comment.equals(review.comment());
    }

    static boolean canReadAll(CurrentUser actor) {
        return "REVIEWER".equals(actor.role()) || "ADMIN".equals(actor.role());
    }

    static boolean canModel(CurrentUser actor) {
        return "DESIGNER".equals(actor.role()) || "ADMIN".equals(actor.role());
    }
}
