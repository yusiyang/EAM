package com.eam.core;

import static com.eam.core.CoreData.*;
import static org.springframework.http.HttpStatus.BAD_REQUEST;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

record SimulationAssessment(Plan plan, List<Finding> findings, List<Edge> edges, String level, String rule) {
    record Target(String assetId, String type, String detail) {}
    record Plan(String requirement, List<Target> targets, LocalDateTime start, LocalDateTime end,
                Integer downtime, String priority, String projectId, Integer effort, String pressure) {
        List<String> validate(CoreData data, String org, Graph graph, String first) {
            text(requirement, "改造需求", 120);
            if (targets == null || targets.isEmpty() || targets.size() > 100 || start == null || end == null || !end.isAfter(start)
                    || downtime == null || downtime < 0 || downtime > Duration.between(start, end).toMinutes()
                    || effort == null || effort < 0 || !Arrays.asList("高","中","低").contains(priority)
                    || !Arrays.asList("高","中","低").contains(pressure)) throw error(BAD_REQUEST,"请检查资产、执行时段、停机分钟、工时及等级");
            var ids = new LinkedHashSet<String>();
            var available = graph.nodes().stream().map(Asset::id).collect(Collectors.toSet());
            for (var target : targets) {
                if (target == null || !available.contains(target.assetId()) || !ids.add(target.assetId()))
                    throw error(BAD_REQUEST,"目标重复或不属于当前基线");
                text(target.type(), "改造类型", 60);
                text(target.detail(), "改造内容", 500);
            }
            if (!ids.iterator().next().equals(first)) throw error(BAD_REQUEST,"主资产不一致");
            if (projectId != null) one(data.jdbc.queryForList("SELECT id FROM eam_project WHERE org_id=? AND id=?", String.class, org, projectId), "项目");
            return List.copyOf(ids);
        }
    }
    record Finding(String assetId, String name, String business, String work, String importance, String dependency,
                   int score, String level, List<String> basis, List<String> hazards, List<String> advice) {}
    static final String RULE = "试算规则（非制度阈值）｜目标/直接/间接 15/10/5，核心或高重要度 +25，命中高峰 +20，调用≥1000次/日 +10，高敏 +15，历史故障 +10，停机≥60分钟 +10、其余停机 +5，停用或换协议 +5。未知项不加分，最高100。重大≥75、较大≥50、一般≥25、其余低，任务取最高分。";
    static String level(int score) { return score >= 75 ? "CRITICAL" : score >= 50 ? "HIGH" : score >= 25 ? "MEDIUM" : "LOW"; }
    static String attr(Asset a, String... keys) {
        for (var key : keys) {
            String value = a.attributes().path(key).asText("").strip();
            if (!value.isEmpty()) return value;
        }
        return "未提供";
    }
    static Boolean peak(Plan p, String hours) {
        try {
            var pair = hours.split("\\s*[-~至]\\s*");
            if (pair.length != 2) return null;
            var from = LocalTime.parse(pair[0]); var to = LocalTime.parse(pair[1]);
            if (from.equals(to)) return null;
            for (int i=-1; i<=1; i++) {
                var day = p.start().toLocalDate().plusDays(i);
                if (p.start().isBefore(day.atTime(to).plusDays(to.isBefore(from) ? 1 : 0)) && p.end().isAfter(day.atTime(from))) return true;
            }
            return false;
        } catch (DateTimeException ex) { return null; }
    }
    static boolean high(String s) { return s.toUpperCase(Locale.ROOT).matches("HIGH|CRITICAL|RESTRICTED|CONFIDENTIAL|核心|高|高敏|机密|重要|重大|一级"); }
    static String dependency(String type) {
        String t = type.toLowerCase(Locale.ROOT);
        if (t.matches(".*(定时|批处理|调度|同步|cron|batch|schedule|sync).*")) return "定时/同步联动";
        if (t.matches(".*(读|写|read|write|crud).*")) return "数据读写";
        if (t.matches(".*(共享|共用|部署|share|deploy|host).*")) return "资源依赖";
        if (t.matches(".*(调用|call|invoke).*")) return "调用";
        return type;
    }
    static SimulationAssessment evaluate(CoreData data, String org, Plan plan, Graph graph, Simulation.Result result) {
        var assets = graph.nodes().stream().collect(Collectors.toMap(Asset::id, a -> a));
        var paths = new LinkedHashMap<String,List<Simulation.Step>>();
        var types = new HashMap<String,String>();
        for (var t : plan.targets()) { paths.put(t.assetId(),List.of()); types.put(t.assetId(),t.type()); }
        result.impactedAssets().forEach(i -> paths.put(i.assetId(), i.path()));
        var incidents = data.jdbc.queryForList("SELECT data_json FROM eam_operation WHERE org_id=? AND collection='interface-incidents'",String.class,org)
                .stream().map(s -> data.decode(s,JsonNode.class).path("interfaceId").asText()).collect(Collectors.groupingBy(s -> s,Collectors.counting()));
        var findings = new ArrayList<Finding>();
        for (var entry : paths.entrySet()) {
            var a = assets.get(entry.getKey()); var path = entry.getValue();
            String root = path.isEmpty() ? a.id() : path.get(0).from();
            String type = types.get(root);
            var basis = new ArrayList<String>(); var hazards = new ArrayList<String>(); var advice = new ArrayList<String>();
            String importance = attr(a,"importance","criticality","重要等级","业务重要度","重要性");
            String sensitivity = attr(a,"sensitivity","sensitivityLevel","数据敏感等级","敏感等级");
            String hours = attr(a,"peakHours","业务高峰时段"); Boolean hit = peak(plan,hours);
            String calls = attr(a,"dailyCalls","日调用次数");
            String failures = attr(a,"incidentCount","历史故障次数");
            long registered = incidents.getOrDefault(a.id(),0L);
            int score = path.isEmpty()?15:path.size()==1?10:5;
            String relation = path.isEmpty()?"改造目标":(path.size()==1?"直接":"间接传递")+" · "+path.stream().map(s -> dependency(s.type())).distinct().collect(Collectors.joining(" → "));
            basis.add(relation+" +"+score);
            boolean frequent = calls.matches("[0-9]{1,18}") && Long.parseLong(calls)>=1000;
            boolean fault = registered>0 || failures.matches("0*[1-9][0-9]*");
            var factors = Map.of("重要度 "+importance,high(importance)?25:0,"高峰 "+hours+(hit==null?"（未判定）":hit?" 命中":" 未命中"), Boolean.TRUE.equals(hit)?20:0,
                    "日调用 "+calls,frequent?10:0,"敏感度 "+sensitivity,high(sensitivity)?15:0,
                    "历史故障 "+failures+" / 关联接口事件 "+registered,fault?10:0,"停机 "+plan.downtime()+" 分钟",plan.downtime()>=60?10:plan.downtime()>0?5:0,
                    "路径起点改造 "+type,type.matches("停用老旧系统|接口协议更换")?5:0);
            for (var factor : new TreeMap<>(factors).entrySet()) { score+=factor.getValue(); basis.add(factor.getKey()+" +"+factor.getValue()); }
            if (Boolean.TRUE.equals(hit) || plan.downtime()>0) { hazards.add("业务冲突：执行窗口可能中断服务"); advice.add("避开高峰，确认切换与回退窗口"); }
            if (a.domain().equals("DATA") || relation.contains("读写") || high(sensitivity)) { hazards.add("数据阻塞：读写可能积压或不一致"); advice.add("备份并验证增量追平与回滚"); }
            if (a.domain().equals("INTEGRATION") || type.contains("协议") || relation.contains("调用")) { hazards.add("接口兼容：调用可能失败"); advice.add("验证新旧契约与调用方兼容性"); }
            if (frequent || relation.contains("资源") || fault) { hazards.add("性能瓶颈：资源争用或故障复发可能延长响应"); advice.add("复核事件，压测并准备限流降级"); }
            String dept=attr(a,"department","所属部门"), source=attr(assets.get(root),"department","所属部门");
            if (!dept.equals("未提供") && !source.equals("未提供") && !dept.equals(source)) { hazards.add(source+" → "+dept+" 跨部门联动可能中断"); advice.add("组织双方联合验收"); }
            if (hazards.isEmpty()) { hazards.add("变更可能引起功能回归"); advice.add("核实依赖并完成回归测试"); }
            score=Math.min(score,100);
            findings.add(new Finding(a.id(),a.name(),attr(a,"businessDomain","所属业务域","业务域"),attr(a,"businessWork","业务工作","业务描述","description"),importance,relation,score,level(score),basis,hazards,advice));
        }
        findings.sort(Comparator.comparingInt(Finding::score).reversed());
        var edges=graph.edges().stream().filter(e -> paths.containsKey(e.sourceId()) && paths.containsKey(e.targetId())).toList();
        return new SimulationAssessment(plan,findings,edges,findings.get(0).level(),RULE);
    }
}
