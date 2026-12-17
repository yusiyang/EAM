package com.eam.core;

import com.eam.security.Access.CurrentUser;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
class ReportSheets {
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    static final String NA = "未标注";
    static final Set<String> TYPES = Set.of("assets","monthly","compliance","legacy","inventory","performance","interfaces","rooms","local","costs","risks","projects","health","documents","baselines","changes");
    record Filter(String kind, LocalDate start, LocalDate end, String business, String severity) {
        boolean includes(LocalDate date, String domain, String level) {
            return (start == null || date != null && !date.isBefore(start)) && (end == null || date != null && !date.isAfter(end))
                    && (business == null || business.isBlank() || business.equals(domain))
                    && (severity == null || severity.isBlank() || Arrays.asList(level.split(",")).contains(severity));
        }
    }
    record Sheet(List<String> columns, List<List<String>> rows, Set<String> domains, String baseline) {}
    record Op(String id, String kind, String name, String status, JsonNode fields, LocalDate date) {
        String get(String key) { return attr(fields,key); }
        boolean closed() { return status.equals("CLOSED"); }
    }
    private final CoreData db;
    private final Governance governance;
    ReportSheets(CoreData db, Governance governance) { this.db=db; this.governance=governance; }
    static String attr(JsonNode fields,String... keys) {
        for (String key: keys) if (fields != null && !fields.path(key).asText("").isBlank()) return fields.path(key).asText().strip();
        return NA;
    }
    static String business(CoreData.Asset a) { return a==null ? NA : attr(a.attributes(),"businessDomain","所属业务域","业务域"); }
    static LocalDate day(OffsetDateTime t) { return t.atZoneSameInstant(ZONE).toLocalDate(); }
    static String rate(long n,long total) { return total==0 ? "—" : String.valueOf(Math.round(1000.0*n/total)/10.0); }
    static String percent(String raw) {
        try { double d=Double.parseDouble(raw.replace("%","")); if(d>=0 && d<=100) return String.valueOf(d); }
        catch(NumberFormatException ignored) { }
        return "—";
    }
    static String grade(double score) { return score>=90 ? "优秀" : score>=75 ? "良好" : score>=60 ? "预警" : "高危"; }
    static double score(List<String> values) {
        int[] weights={20,20,20,15,10,15}; double sum=0, total=0;
        for(int i=0;i<weights.length;i++) if(!values.get(i).equals("—")) {
            sum+=Double.parseDouble(values.get(i))*weights[i]; total+=weights[i];
        }
        return Math.round(sum*10/total)/10.0;
    }
    private static List<String> health(CoreData.Asset a,List<Op> risks,List<Governance.Change> changes) {
        var fields=a.attributes();
        var ledger=List.of(a.code(),a.name(),a.type(),business(a),attr(fields,"owner","负责人","责任人"),attr(fields,"department","所属部门","部门"));
        String compliance=switch(attr(fields,"complianceStatus","合规状态")) {
            case "COMPLIANT","合规" -> "100";
            case "NON_COMPLIANT","不合规" -> "0";
            default -> percent(attr(fields,"complianceRate","合规达标率"));
        };
        var legacy=risks.stream().filter(r->Set.of("OBSOLESCENCE","REDUNDANCY").contains(r.get("riskType"))).toList();
        var reviewed=changes.stream().filter(c->c.round()>1 || Set.of("RETURNED","APPROVED","PUBLISHED","RELEASED").contains(c.status())).toList();
        var parts=List.of(rate(ledger.stream().filter(v->!NA.equals(v)&&!v.isBlank()).count(),ledger.size()),compliance,
                rate(risks.stream().filter(Op::closed).count(),risks.size()),
                rate(reviewed.stream().filter(c->c.round()==1 && !c.status().equals("RETURNED")).count(),reviewed.size()),
                rate(legacy.stream().filter(Op::closed).count(),legacy.size()),percent(attr(fields,"successRate","availabilityPercent","调用成功率","接口稳定性")));
        double value=score(parts);
        var row=new ArrayList<>(List.of(a.name(),business(a),String.valueOf(value),grade(value)));
        row.addAll(parts); row.addAll(List.of(a.id(),a.domain(),a.code())); return row;
    }
    record Network(Map<String,String> nodes,List<CoreData.Edge> edges) {}
    Network network(CurrentUser actor,Sheet sheet) {
        var codes=sheet.rows().stream().map(r->List.of(r.get(2),r.get(3))).collect(Collectors.toSet());
        var graph=db.graph(actor.orgId(),sheet.baseline());
        var allowed=new LinkedHashMap<String,String>();
        for(var a:graph.nodes()) if(codes.contains(List.of(a.code(),a.domain())))allowed.put(a.id(),a.name());
        var edges=graph.edges().stream().filter(e->allowed.containsKey(e.sourceId())&&allowed.containsKey(e.targetId())).toList();
        var nodes=new LinkedHashMap<String,String>();
        for(var e:edges) {
            if(nodes.size()>=9)break;
            nodes.put(e.sourceId(),allowed.get(e.sourceId()));nodes.put(e.targetId(),allowed.get(e.targetId()));
        }
        return new Network(nodes,edges.stream().filter(e->nodes.containsKey(e.sourceId())&&nodes.containsKey(e.targetId())).toList());
    }
    static String levels(List<Op> items) { return items.stream().map(r->r.get("severity")).distinct().sorted().collect(Collectors.joining(",")); }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Sheet read(CurrentUser actor, Filter f) {
        String org=actor.orgId(), baseline=db.baseline(org,false), kind=f.kind();
        var assets=db.assets(org,baseline,"");
        var index=assets.stream().collect(Collectors.toMap(CoreData.Asset::id,a->a));
        var domains=new TreeSet<String>(); assets.forEach(a->domains.add(business(a)));
        var rows=new ArrayList<List<String>>();
        var ops=db.jdbc.query("""
                select id,collection,name,status,data_json,updated_at from eam_operation where org_id=? and collection in
                ('risks','remediations','tech-costs','interface-incidents','retirements','app-assessments','business-assessments') order by code
                """,(rs,i)->new Op(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),db.node(rs.getString(5)),day(rs.getObject(6,OffsetDateTime.class))),org);
        var risks=ops.stream().filter(r->r.kind.equals("risks")).collect(Collectors.groupingBy(r->r.get("assetId")));
        var actions=ops.stream().filter(r->r.kind.equals("remediations")).collect(Collectors.groupingBy(r->r.get("riskId")));
        var changes=Set.of("monthly","changes","health").contains(kind) ? governance.changes(actor) : List.<Governance.Change>of();
        var byAsset=changes.stream().filter(c->c.assetId()!=null).collect(Collectors.groupingBy(Governance.Change::assetId));
        var dates=new HashMap<String,Map<String,String>>();
        var departments=new HashMap<String,String>();var projectDomains=new HashMap<String,String>();var projectTypes=new HashMap<String,String>();
        if(Set.of("projects","risks","legacy","compliance").contains(kind)) {
            db.jdbc.query("select record_id,action,occurred_at from eam_catalog_audit where org_id=? and collection=? and action in ('create','close','start_implementation','go_live','closeout') order by id",rs->{
                dates.computeIfAbsent(rs.getString(1),k->new HashMap<>()).put(rs.getString(2),day(rs.getObject(3,OffsetDateTime.class)).toString());
            },org,kind.equals("projects")?"projects":"risks");
            db.jdbc.query("select id,data_json from eam_project where org_id=?",rs->{
                var fields=db.node(rs.getString(2));departments.put(rs.getString(1),attr(fields,"department"));projectDomains.put(rs.getString(1),attr(fields,"businessDomain"));
            },org);
            if(kind.equals("projects")) db.jdbc.query("select project_id,payload_json from eam_project_detail where org_id=? and kind='PROFILE' order by id",rs->{
                projectTypes.put(rs.getString(1),attr(db.node(rs.getString(2)),"type"));
            },org);
        }
        String header=switch(kind) {
            case "assets" -> "资产 业务域 编码 架构域 类型 状态 版本 风险等级 更新日";
            case "health" -> "资产 业务域 得分 等级 台账完整 合规达标 风险处置 变更规范 老旧治理 接口稳定 资产ID 架构域 编码";
            case "monthly" -> "月份 业务域 工单状态 工单数";
            case "changes" -> "工单 业务域 状态 轮次 提交日 编号";
            case "compliance","legacy","risks" -> "风险 业务域 资产 风险类型 风险等级 状态 到期日 整改任务及状态 更新日 产生日期 关闭日期 责任部门 资产大类";
            case "inventory" -> "资产 业务域 台账数量 实盘数量 核对结果 盘点日期";
            case "performance" -> "部门 业务域 资产数 风险数 已闭环 闭环率%";
            case "interfaces" -> "接口 业务域 调用次数 成功率% 平均耗时ms 运行事件数 未关闭事件";
            case "rooms" -> "资产 业务域 机房 机柜 CPU核 内存GB 存储GB 占用率%";
            case "local" -> "资产 业务域 信创适配 替换状态 完成进度%";
            case "costs" -> "成本项目 业务域 类型 金额 币种 开始 结束 状态";
            case "projects" -> "项目 业务域 部门 状态 计划开始 计划完成 更新日 改造类型 登记日期 启动日期 上线日期 竣工日期";
            case "baselines" -> "基线 业务域 版本 状态 发布日";
            case "documents" -> "文档 业务域 状态 更新日";
            default -> throw new IllegalArgumentException("Unknown report");
        };
        var groups=new TreeMap<List<String>,long[]>(Comparator.comparing((List<String> k)->k.get(0)).thenComparing(k->k.get(1)).thenComparing(k->k.size()>2?k.get(2):""));
        for(var c:changes) {
            String domain=business(index.get(c.assetId())); LocalDate date=day(c.createdAt());
            if(!f.includes(date,domain,levels(risks.getOrDefault(c.assetId(),List.of())))) continue;
            if(kind.equals("monthly")) groups.computeIfAbsent(List.of(YearMonth.from(date).toString(),domain,c.status()),k->new long[1])[0]++;
            if(kind.equals("changes")) rows.add(List.of(Objects.toString(c.name(),c.id()),domain,c.status(),""+c.round(),date.toString(),c.id()));
        }
        var incidents=ops.stream().filter(o->o.kind.equals("interface-incidents")).collect(Collectors.groupingBy(o->o.get("interfaceId")));
        for(var a:assets) {
            String domain=business(a); var fields=a.attributes(); var linked=risks.getOrDefault(a.id(),List.of()); String level=levels(linked);
            LocalDate date=day(a.updatedAt());
            if(!f.includes(date,domain,level)) continue;
            switch(kind) {
                case "assets" -> rows.add(List.of(a.name(),domain,a.code(),a.domain(),a.type(),a.status(),""+a.version(),level,date.toString()));
                case "health" -> rows.add(health(a,linked.stream().filter(r->!r.get("sourceRef").equals("HEALTH")).toList(),byAsset.getOrDefault(a.id(),List.of())));
                case "inventory" -> {
                    String book=attr(fields,"bookQuantity","台账数量"), actual=attr(fields,"actualQuantity","实盘数量");
                    String check=attr(fields,"inventoryResult","核对结果");
                    if(check.equals(NA)&&!book.equals(NA)&&!actual.equals(NA)) check=book.equals(actual)?"一致":"差异";
                    rows.add(List.of(a.name(),domain,book,actual,check,attr(fields,"inventoryDate","盘点日期")));
                }
                case "performance" -> {
                    var totals=groups.computeIfAbsent(List.of(attr(fields,"department","所属部门","部门"),domain),k->new long[3]);
                    totals[0]++; totals[1]+=linked.size(); totals[2]+=linked.stream().filter(Op::closed).count();
                }
                case "interfaces" -> {
                    var events=incidents.getOrDefault(a.id(),List.of());
                    if(a.type().contains("INTERFACE")||a.type().contains("API")||!events.isEmpty()||!attr(fields,"callCount","调用次数").equals(NA))
                        rows.add(List.of(a.name(),domain,attr(fields,"callCount","调用次数"),attr(fields,"successRate","调用成功率"),attr(fields,"avgLatencyMs","平均耗时"),""+events.size(),""+events.stream().filter(o->!o.closed()).count()));
                }
                case "rooms" -> {
                    String room=attr(fields,"room","dataCenter","机房","所属机房");
                    if(!room.equals(NA)||a.type().contains("ROOM")) rows.add(List.of(a.name(),domain,room,attr(fields,"rack","机柜"),attr(fields,"cpuCores","CPU核"),attr(fields,"memoryGB","内存GB"),attr(fields,"storageGB","存储GB"),attr(fields,"utilization","占用率")));
                }
                case "local" -> {
                    String fit=attr(fields,"xinchuang","信创适配","信创适配状态"), state=attr(fields,"replacementStatus","替换状态"), progress=attr(fields,"replacementProgress","替换进度");
                    if(!Set.of(NA).contains(fit)||!state.equals(NA)||!progress.equals(NA)) rows.add(List.of(a.name(),domain,fit,state,progress));
                }
            }
        }
        groups.forEach((key,v)->{
            var line=new ArrayList<>(key); for(long n:v) line.add(""+n);
            if(v.length==3) line.add(rate(v[2],v[1])); rows.add(line);
        });
        for(var op:ops) {
            if(op.kind.equals("risks") && Set.of("risks","legacy","compliance").contains(kind)) {
                var a=index.get(op.get("assetId")); String domain=business(a), type=op.get("riskType");
                var events=dates.getOrDefault(op.id,Map.of());String created=events.getOrDefault("create",NA);
                if(domain.equals(NA))domain=projectDomains.getOrDefault(op.get("projectId"),NA);
                domains.add(domain);
                String department=a==null?NA:attr(a.attributes(),"department","所属部门","部门");
                if(department.equals(NA))department=departments.getOrDefault(op.get("projectId"),NA);
                if(kind.equals("legacy")&&!Set.of("REDUNDANCY","OBSOLESCENCE").contains(type) || kind.equals("compliance")&&!type.equals("COMPLIANCE") || !f.includes(created.equals(NA)?null:LocalDate.parse(created),domain,op.get("severity"))) continue;
                rows.add(List.of(op.name,domain,a==null?NA:a.name(),type,op.get("severity"),op.status,op.get("dueDate"),actions.getOrDefault(op.id,List.of()).stream().map(x->x.name+" · "+x.status).collect(Collectors.joining("、")),op.date.toString(),created,op.closed()?events.getOrDefault("close",NA):NA,department,a==null?NA:a.type()));
            }
            if(kind.equals("costs") && op.kind.equals("tech-costs")) {
                String id=op.get("componentAssetId"),domain=business(index.get(id));
                if(f.includes(op.date,domain,levels(risks.getOrDefault(id,List.of())))) rows.add(List.of(op.name,domain,op.get("costType"),op.get("amount"),op.get("currency"),op.get("periodStart"),op.get("periodEnd"),op.status));
            }
        }
        if(kind.equals("baselines")) db.jdbc.query("select id,sequence_number,created_at from eam_baseline where org_id=? order by sequence_number desc",rs->{
            var date=day(rs.getObject(3,OffsetDateTime.class));
            if(f.includes(date,NA,"")) rows.add(List.of(rs.getString(1),NA,rs.getString(2),rs.getString(1).equals(baseline)?"当前":"历史",date.toString()));
        },org);
        if(kind.equals("documents")) db.jdbc.query("select file_name,created_at from eam_attachment where org_id=? and owner_id=? order by created_at desc",rs->{
            var date=day(rs.getObject(2,OffsetDateTime.class));
            if(f.includes(date,NA,"")) rows.add(List.of(rs.getString(1),NA,"本人上传",date.toString()));
        },org,actor.id());
        if(kind.equals("projects")) db.jdbc.query("select name,status,data_json,updated_at,id from eam_project where org_id=? order by code",rs->{
            String projectId=rs.getString(5); var events=dates.getOrDefault(projectId,Map.of());
            var fields=db.node(rs.getString(3)); String domain=attr(fields,"businessDomain"); domains.add(domain); var date=day(rs.getObject(4,OffsetDateTime.class));
            if(f.includes(date,domain,levels(ops.stream().filter(o->o.kind.equals("risks")&&o.get("projectId").equals(projectId)).toList()))) rows.add(List.of(rs.getString(1),domain,attr(fields,"department"),rs.getString(2),attr(fields,"plannedStart"),attr(fields,"plannedEnd"),date.toString(),projectTypes.getOrDefault(projectId,NA),events.getOrDefault("create",NA),events.getOrDefault("start_implementation",NA),events.getOrDefault("go_live",NA),events.getOrDefault("closeout",NA)));
        },org);
        if(kind.equals("health")) rows.sort(Comparator.comparingDouble(r->Double.parseDouble(r.get(2))));
        return new Sheet(Arrays.asList(header.split(" ")),rows,domains,baseline);
    }
}
