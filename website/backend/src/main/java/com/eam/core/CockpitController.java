package com.eam.core;

import com.eam.security.Access;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/workbench/cockpit")
class CockpitController {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final String UNKNOWN = "未标注";
    private final CoreData data;

    CockpitController(CoreData data) { this.data = data; }

    record Link(String id, String name, String domain) {}

    @GetMapping("/assets")
    List<Link> assets(@RequestParam(value = "keyword", defaultValue = "") String keyword,
                      @RequestParam(value = "ids", required = false) List<String> ids) {
        String org = Access.user().orgId();
        List<Object> args = new ArrayList<>();
        args.add(org);
        args.add(data.baseline(org, false));
        String condition;
        if (ids != null) {
            if (ids.isEmpty() || ids.size() > 100) return List.of();
            condition = " AND a.id IN (" + String.join(",", Collections.nCopies(ids.size(), "?")) + ")";
            args.addAll(ids);
        } else {
            condition = " AND (LOWER(a.code) LIKE ? OR LOWER(v.asset_name) LIKE ?) ORDER BY a.code, a.id LIMIT 30";
            String pattern = "%" + keyword.strip().toLowerCase(Locale.ROOT) + "%";
            args.add(pattern);
            args.add(pattern);
        }
        return data.jdbc.query("""
                SELECT a.id, v.asset_name, a.domain FROM eam_baseline_member m
                JOIN eam_asset a ON a.org_id = m.org_id AND a.id = m.asset_id
                JOIN eam_asset_version v ON v.org_id = m.org_id AND v.asset_id = m.asset_id AND v.version_number = m.version_number
                WHERE m.org_id = ? AND m.baseline_id = ?
                """ + condition, (rs,n) -> new Link(rs.getString(1),rs.getString(2),rs.getString(3)), args.toArray());
    }

    static String attr(JsonNode json, String... names) {
        for (String name : names) {
            String value = json.path(name).asText("").strip();
            if (!value.isEmpty()) return value;
        }
        return UNKNOWN;
    }

    static LocalDate date(String text) {
        try { return LocalDate.parse(text); }
        catch (DateTimeException ex) { return null; }
    }

    static String age(String text, LocalDate today) {
        LocalDate start = date(text);
        if (start == null) return UNKNOWN;
        if (start.isAfter(today)) return "未投产";
        int years = Period.between(start, today).getYears();
        return years < 1 ? "不足1年" : years < 3 ? "1至不足3年" : years < 5 ? "3至不足5年" : "5年及以上";
    }

    static class Risk {
        int count;
        boolean high;
        final Set<String> types = new HashSet<>();
    }

    record Detail(String id, String name, String code, String domain, String business, int risks,
                  boolean high, boolean due, LocalDate updated, LocalDate added, LocalDate retired) {}

    static class Summary {
        final Map<String, Set<String>> options = new TreeMap<>();
        final Map<String, Map<String, Integer>> charts = new TreeMap<>();
        final Map<String, Integer> metrics = new LinkedHashMap<>();
        final List<Detail> rows = new ArrayList<>();
        final LocalDate today;
        final Map<String, String> filters;
        final long offset;
        int matches;

        Summary(LocalDate today, Map<String, String> filters, int page) {
            this.today = today;
            this.filters = filters;
            offset = (Math.max(1, page) - 1L) * 10;
            for (String key : List.of("total", "risk", "high", "due", "adapted", "secret", "added", "retired", "priorAdded", "priorRetired")) metrics.put(key, 0);
            for (String key : List.of("domain", "maturity", "riskType", "adaptation", "classification", "added", "retired")) charts.put(key, new TreeMap<>());
            for (int i = 0; i < 12; i++) {
                String month = YearMonth.from(today.minusMonths(i)).toString();
                charts.get("added").put(month, 0);
                charts.get("retired").put(month, 0);
            }
        }

        void event(String key, LocalDate day, String prior) {
            if (day == null || day.isAfter(today)) return;
            YearMonth month = YearMonth.from(day);
            charts.get(key).computeIfPresent(month.toString(), (k, n) -> n + 1);
            if (month.equals(YearMonth.from(today))) increment(key);
            if (month.equals(YearMonth.from(today.minusYears(1))) && !day.isAfter(today.minusYears(1))) increment(prior);
        }

        void increment(String key) { metrics.merge(key, 1, Integer::sum); }

        void accept(Detail row, Map<String, String> dims, Risk risk) {
            boolean include = true;
            for (var dim : dims.entrySet()) {
                options.computeIfAbsent(dim.getKey(), k -> new TreeSet<>()).add(dim.getValue());
                String expected = filters.getOrDefault(dim.getKey(), "");
                if (!expected.isEmpty() && !expected.equals(dim.getValue())) include = false;
            }
            if (!include) return;
            increment("total");
            for (var dim : dims.entrySet()) {
                var chart = charts.get(dim.getKey());
                if (chart != null) chart.merge(dim.getValue(), 1, Integer::sum);
            }
            for (String type : risk.types) charts.get("riskType").merge(type, 1, Integer::sum);
            boolean adapted = Set.of("已适配", "ADAPTED").contains(dims.get("adaptation"));
            boolean secret = Set.of("核心涉密", "涉密", "秘密", "机密", "绝密").contains(dims.get("classification"));
            if (adapted) increment("adapted");
            if (secret) increment("secret");
            if (row.high) increment("high");
            if (row.due) increment("due");
            metrics.merge("risk", row.risks, Integer::sum);
            event("added", row.added, "priorAdded");
            event("retired", row.retired, "priorRetired");
            String value = filters.getOrDefault("value", "");
            boolean show = switch (filters.getOrDefault("focus", "priority")) {
                case "priority" -> row.high || row.due;
                case "high" -> row.high;
                case "due" -> row.due;
                case "risk" -> row.risks > 0;
                case "riskType" -> risk.types.contains(value);
                case "secret" -> secret;
                case "adapted" -> adapted;
                case "added" -> inMonth(row.added, value);
                case "retired" -> inMonth(row.retired, value);
                case "total" -> true;
                default -> value.equals(dims.get(filters.get("focus")));
            };
            if (show && matches++ >= offset && rows.size() < 10) rows.add(row);
        }

        boolean inMonth(LocalDate day, String month) {
            return day != null && !day.isAfter(today) && YearMonth.from(day).toString().equals(month);
        }
    }

    @GetMapping
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> summary(@RequestParam Map<String, String> params,
                                       @RequestParam(value = "page", defaultValue = "1") int page) {
        var actor = Access.user();
        String org = actor.orgId();
        String baseline = data.baseline(org, false);
        var now = OffsetDateTime.now(ZONE);
        LocalDate today = now.toLocalDate();
        var summary = new Summary(today, params, page);
        var risks = new HashMap<String, Risk>();
        var retired = new HashMap<String, LocalDate>();
        data.jdbc.query("""
                SELECT collection, data_json, risk_severity FROM eam_operation WHERE org_id = ? AND
                ((collection = 'risks' AND status <> 'CLOSED') OR (collection = 'retirements' AND status = 'EXECUTED'))
                """, (RowCallbackHandler) rs -> {
            JsonNode fields = data.node(rs.getString(2));
            String id = fields.path("assetId").asText("");
            if ("risks".equals(rs.getString(1))) {
                summary.metrics.merge("open", 1, Integer::sum);
                if (id.isBlank()) return;
                Risk risk = risks.computeIfAbsent(id, k -> new Risk());
                risk.count++;
                risk.high |= "HIGH".equals(rs.getString(3)) || "CRITICAL".equals(rs.getString(3));
                risk.types.add(attr(fields, "riskType"));
            } else if ("DECOMMISSION".equals(fields.path("disposition").asText())) {
                var effective = date(fields.path("effectiveDate").asText());
                if (effective != null && !effective.isAfter(today)) retired.merge(id, effective, (a,b) -> a.isBefore(b) ? a : b);
            }
        }, org);
        summary.metrics.putIfAbsent("open", 0);
        if (Governance.canReadAll(actor)) {
            summary.metrics.put("pending", data.jdbc.queryForObject("""
                    SELECT (SELECT COUNT(*) FROM eam_change WHERE org_id = ? AND status = 'PENDING_REVIEW' AND author_id <> ?)
                         + (SELECT COUNT(*) FROM eam_import_batch WHERE org_id = ? AND state = 'IN_REVIEW')
                         + (SELECT COUNT(*) FROM eam_er_import WHERE org_id = ? AND state = 'IN_REVIEW')
                    """, Integer.class, org, actor.id(), org, org));
        }
        Risk none = new Risk();
        data.jdbc.query(connection -> {
            var statement = connection.prepareStatement("""
                    SELECT a.id, a.domain, a.code, v.asset_name, v.attributes_json, v.created_at, first_v.created_at
                    FROM eam_baseline_member m
                    JOIN eam_asset a ON a.org_id = m.org_id AND a.id = m.asset_id
                    JOIN eam_asset_version v ON v.org_id = m.org_id AND v.asset_id = m.asset_id AND v.version_number = m.version_number
                    LEFT JOIN eam_asset_version first_v ON first_v.org_id = m.org_id AND first_v.asset_id = m.asset_id AND first_v.version_number = 1
                    WHERE m.org_id = ? AND m.baseline_id = ? ORDER BY m.asset_id
                    """);
            statement.setString(1, org);
            statement.setString(2, baseline);
            statement.setFetchSize(500);
            return statement;
        }, (RowCallbackHandler) rs -> {
            String id = rs.getString(1);
            var attrs = data.node(rs.getString(5));
            var updated = rs.getObject(6, OffsetDateTime.class).atZoneSameInstant(ZONE).toLocalDate();
            var first = rs.getObject(7, OffsetDateTime.class);
            var risk = risks.getOrDefault(id, none);
            String business = attr(attrs, "businessDomain", "所属业务域", "业务域");
            String department = attr(attrs, "organization", "department", "branchName", "所属组织", "所属机构");
            var row = new Detail(id, rs.getString(4), rs.getString(3), rs.getString(2), business, risk.count, risk.high,
                    !updated.isAfter(today.minusDays(90)), updated, first == null ? null : first.atZoneSameInstant(ZONE).toLocalDate(), retired.get(id));
            summary.accept(row, Map.of("domain", row.domain, "business", business,
                    "organization", UNKNOWN.equals(department) ? org : department,
                    "age", age(attr(attrs, "goLiveDate", "投产日期"), today),
                    "classification", attr(attrs, "classification", "密级"), "adaptation", attr(attrs, "adaptation", "信创状态"),
                    "maturity", attr(attrs, "maturityLevel", "maturity", "成熟度等级", "成熟度")), risk);
        });
        return Map.of("options", summary.options, "metrics", summary.metrics, "charts", summary.charts,
                "rows", summary.rows, "matches", summary.matches, "asOf", now.toString(), "baseline", baseline == null ? "" : baseline);
    }
}
