package com.eam.core;

import static com.eam.core.CoreData.*;

import com.eam.security.Access.CurrentUser;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class Reports {
    private final CoreData data;
    private final Governance governance;
    private final Releases releases;

    Reports(CoreData data, Governance governance, Releases releases) {
        this.data = data;
        this.governance = governance;
        this.releases = releases;
    }

    record Overview(int assetCount, long pendingCount, int baselineCount, long riskCount, Map<String, Object> counts,
                    List<Governance.Change> recent, String baselineId, String orgId, OffsetDateTime asOf) {}
    record ApprovalItem(String id, String source, String title, String status, String author, String authorId,
                        OffsetDateTime createdAt, String link, int itemCount, int linkCount, int issueCount, String round) {}
    record Export(String kind, String csv) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Overview overview(CurrentUser actor) {
        String org = actor.orgId();
        String baseline = data.baseline(org, false);
        var changes = governance.changes(actor);
        var domains = new LinkedHashMap<String, Long>();
        for (String domain : DOMAINS) {
            domains.put(domain, 0L);
        }
        data.jdbc.query("""
                SELECT a.domain, COUNT(*) FROM eam_baseline_member m
                JOIN eam_asset a ON a.org_id=m.org_id AND a.id=m.asset_id
                WHERE m.org_id=? AND m.baseline_id=? GROUP BY a.domain
                """, rs -> { domains.put(rs.getString(1), rs.getLong(2)); }, org, baseline);
        int assetCount = domains.values().stream().mapToInt(Long::intValue).sum();
        var statuses = new LinkedHashMap<String, Long>();
        changes.forEach(change -> statuses.merge(change.status(), 1L, Long::sum));
        long pending = statuses.getOrDefault(Governance.PENDING_REVIEW, 0L);
        if (Governance.canReadAll(actor)) {
            pending += countInReview("eam_import_batch", org) + countInReview("eam_er_import", org);
        }
        int baselineCount = data.jdbc.queryForObject("SELECT COUNT(*) FROM eam_baseline WHERE org_id = ?", Integer.class, org);
        return new Overview(assetCount, pending, baselineCount, riskCount(org),
                Map.of("assetsByDomain", domains, "changesByStatus", statuses), changes.stream().limit(8).toList(),
                baseline, org, now());
    }

    private long countInReview(String table, String org) {
        String safe = "eam_er_import".equals(table) ? "eam_er_import" : "eam_import_batch";
        return data.jdbc.queryForObject("SELECT COUNT(*) FROM " + safe + " WHERE org_id = ? AND state = 'IN_REVIEW'", Long.class, org);
    }

    List<ApprovalItem> approvals(CurrentUser actor) {
        if (!Governance.canReadAll(actor)) return List.of();
        String org = actor.orgId();
        var items = new ArrayList<ApprovalItem>();
        for (var change : governance.changes(actor)) {
            if (Governance.PENDING_REVIEW.equals(change.status()) && !actor.id().equals(change.authorId())) {
                items.add(new ApprovalItem(change.id(), "CHANGE", change.name() == null || change.name().isBlank() ? change.reason() : change.name(),
                        change.status(), change.author(), change.authorId(), change.createdAt(), "/governance?change=" + change.id(),
                        1, 0, 0, String.valueOf(change.round())));
            }
        }
        data.jdbc.query("""
                SELECT b.id, b.source_set, b.package_version, b.state, b.creator_id, b.created_at, b.item_count, b.link_count,
                    b.issue_count, u.display_name
                FROM eam_import_batch b LEFT JOIN eam_user u ON u.id = b.creator_id
                WHERE b.org_id = ? AND b.state = 'IN_REVIEW' ORDER BY b.created_at DESC
                """, rs -> {
            String version = rs.getString("package_version");
            String title = rs.getString("source_set") + (version == null || version.isBlank() ? "" : " · " + version);
            String author = rs.getString("display_name");
            items.add(new ApprovalItem(rs.getString("id"), "IMPORT", title, rs.getString("state"),
                    author == null ? rs.getString("creator_id") : author, rs.getString("creator_id"),
                    rs.getObject("created_at", OffsetDateTime.class), "/imports?batch=" + rs.getString("id"),
                    rs.getInt("item_count"), rs.getInt("link_count"), rs.getInt("issue_count"), null));
        }, org);
        data.jdbc.query("""
                SELECT b.id, b.source_set, b.package_version, b.state, b.creator_id, b.created_at, b.card_count, b.edge_count,
                    b.issue_count, b.round_number, u.display_name
                FROM eam_er_import b LEFT JOIN eam_user u ON u.id = b.creator_id
                WHERE b.org_id = ? AND b.state = 'IN_REVIEW' ORDER BY b.created_at DESC
                """, rs -> {
            String version = rs.getString("package_version");
            String title = "ER图 · " + rs.getString("source_set") + (version == null || version.isBlank() ? "" : " · " + version);
            String author = rs.getString("display_name");
            items.add(new ApprovalItem(rs.getString("id"), "ER_IMPORT", title, rs.getString("state"),
                    author == null ? rs.getString("creator_id") : author, rs.getString("creator_id"),
                    rs.getObject("created_at", OffsetDateTime.class), "/er?tab=batches&batch=" + rs.getString("id"),
                    rs.getInt("card_count"), rs.getInt("edge_count"), rs.getInt("issue_count"), String.valueOf(rs.getInt("round_number"))));
        }, org);
        items.sort(Comparator.comparing(ApprovalItem::createdAt, Comparator.nullsLast(Comparator.reverseOrder())));
        return items;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Export export(CurrentUser actor, String requestedKind) {
        String kind = requestedKind.strip().toLowerCase(Locale.ROOT);
        String org = actor.orgId();
        var csv = new StringBuilder();
        switch (kind) {
            case "assets", "asset_inventory" -> {
                row(csv, "id", "code", "name", "domain", "type", "status", "version");
                data.assets(org, data.baseline(org, false), "").forEach(asset -> row(csv, asset.id(), asset.code(), asset.name(),
                        asset.domain(), asset.type(), asset.status(), asset.version()));
            }
            case "changes", "change_summary" -> {
                row(csv, "id", "name", "status", "round", "reason", "author", "createdAt", "baselineId");
                governance.changes(actor).forEach(change -> row(csv, change.id(), change.name(), change.status(), change.round(),
                        change.reason(), change.author(), change.createdAt(), change.baselineId()));
            }
            case "baselines" -> {
                row(csv, "id", "code", "status", "version", "previousId", "changeId", "assetCount", "publishedAt");
                releases.baselines(org).forEach(baseline -> row(csv, baseline.id(), baseline.code(), baseline.status(),
                        baseline.version(), baseline.previousId(), baseline.changeId(), baseline.assetCount(), baseline.publishedAt()));
            }
            case "risks", "risk_register" -> {
                row(csv, "id", "code", "name", "status", "severity", "projectId", "updatedAt");
                if (operationsInstalled()) {
                    data.jdbc.query("""
                            SELECT id, code, name, status, risk_severity, project_id, updated_at FROM eam_operation
                            WHERE org_id = ? AND collection = 'risks' ORDER BY code, id
                            """, rs -> {
                        row(csv, rs.getString("id"), rs.getString("code"), rs.getString("name"), rs.getString("status"),
                                rs.getString("risk_severity"), rs.getString("project_id"), rs.getObject("updated_at"));
                    }, org);
                }
            }
            case "summary" -> {
                var summary = overview(actor);
                row(csv, "orgId", "baselineId", "asOf", "assetCount", "pendingCount", "baselineCount", "riskCount");
                row(csv, org, summary.baselineId(), summary.asOf(), summary.assetCount(), summary.pendingCount(),
                        summary.baselineCount(), summary.riskCount());
            }
            default -> throw error(HttpStatus.BAD_REQUEST, "Unknown report kind");
        }
        return new Export(kind, csv.toString());
    }

    private long riskCount(String org) {
        if (!operationsInstalled()) {
            return 0;
        }
        return data.jdbc.queryForObject("SELECT COUNT(*) FROM eam_operation WHERE org_id = ? AND collection = 'risks'",
                Long.class, org);
    }

    private boolean operationsInstalled() {
        return Boolean.TRUE.equals(data.jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM information_schema.tables
                WHERE table_schema = CURRENT_SCHEMA() AND LOWER(table_name) = 'eam_operation')
                """, Boolean.class));
    }

    private static void row(StringBuilder csv, Object... cells) {
        var values = new java.util.StringJoiner(",");
        for (Object cell : cells) {
            var value = cell == null ? "" : cell.toString();
            int first = value.codePoints().filter(ch -> !Character.isWhitespace(ch) && !Character.isSpaceChar(ch)
                    && ch != 0xFEFF).findFirst().orElse(-1);
            if (first != -1 && "=+-@＝＋－＠".indexOf(first) >= 0
                    || value.startsWith("\t") || value.startsWith("\r") || value.startsWith("\n")) {
                value = "'" + value;
            }
            values.add("\"" + value.replace("\"", "\"\"") + "\"");
        }
        csv.append(values).append("\r\n");
    }
}
