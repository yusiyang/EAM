package com.eam.core;

import static com.eam.core.CoreData.*;
import static org.springframework.http.HttpStatus.*;
import com.eam.catalog.SimulationCatalog;
import com.eam.security.Access;
import java.time.LocalDate;
import java.util.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/simulation")
class SimulationController {
    private final CoreData data;
    private final Simulation simulation;
    private final Governance governance;
    private final SimulationCatalog catalog;

    SimulationController(CoreData data, Simulation simulation, Governance governance, SimulationCatalog catalog) {
        this.data=data;
        this.simulation=simulation;
        this.governance=governance;
        this.catalog=catalog;
    }

    record Owner(String id, String name) {}
    record Report(String notes, String emergencyPlan, int revision) {}
    record Assignment(String assetId, String owner, LocalDate due, String action) {}
    record Selection(List<String> runs, String changeId, String reason) {}
    record Evidence(String evidence, String changeId) {}
    record Binding(String runId, String changeId, String status, int round) {}

    @PostMapping("/batch")
    @Transactional
    public List<Simulation.Run> batch(@RequestBody List<Simulation.Request> requests) {
        Access.require("ADMIN","DESIGNER","REVIEWER");
        if (requests.isEmpty() || requests.size()>10 || requests.stream().anyMatch(r -> r==null || r.plan()==null)
                || requests.stream().map(r -> r.plan().requirement()).distinct().count()!=1)
            throw error(BAD_REQUEST,"每批提交同一需求的 1 至 10 个方案");
        var actor=Access.user();
        data.baseline(actor.orgId(),true);
        return requests.stream().map(r -> simulation.run(actor,r)).toList();
    }

    @GetMapping("/owners")
    List<Owner> owners() {
        Access.require("ADMIN","DESIGNER");
        return data.jdbc.query("SELECT id,display_name,username FROM eam_user WHERE org_id=? AND active=TRUE AND role IN ('ADMIN','DESIGNER') ORDER BY display_name",
                (rs,n) -> new Owner(rs.getString(1),rs.getString(2)+" · "+rs.getString(3)),Access.user().orgId());
    }

    @GetMapping("/bindings")
    List<Binding> bindings() {
        var actor=Access.user();
        return data.jdbc.query("""
                SELECT s.run_id,s.change_id,c.status,s.change_round FROM eam_simulation_selection s
                JOIN eam_change c ON c.id=s.change_id AND c.current_round=s.change_round
                WHERE c.org_id=? AND (?=TRUE OR c.author_id=? OR c.status='RELEASED')
                """,(rs,n)->new Binding(rs.getString(1),rs.getString(2),rs.getString(3),rs.getInt(4)),
                actor.orgId(),Governance.canReadAll(actor),actor.id());
    }

    private Simulation.Run lock(String id) {
        String org=Access.user().orgId();
        one(data.jdbc.queryForList("SELECT id FROM eam_simulation_run WHERE org_id=? AND id=? FOR UPDATE",String.class,org,id),"仿真任务");
        return simulation.run(org,id);
    }

    @PostMapping("/runs/{id}/report")
    @Transactional
    public Simulation.Run save(@PathVariable String id,@RequestBody Report body) {
        Access.require("ADMIN","DESIGNER","REVIEWER");
        var run=lock(id);
        if (run.caseId()!=null || run.revision()!=body.revision()) throw error(CONFLICT,"报告已归档或发生变化");
        String notes=Objects.toString(body.notes(),""), plan=Objects.toString(body.emergencyPlan(),"");
        if (notes.length()>4000 || plan.length()>4000) throw error(BAD_REQUEST,"每项最多4000字");
        data.jdbc.update("UPDATE eam_simulation_run SET report_notes=?,emergency_plan=?,report_revision=report_revision+1 WHERE id=?",notes,plan,id);
        data.audit(Access.user(),"SIMULATION_REPORT_SAVED","SIMULATION",id,Map.of("revision",run.revision()+1));
        return simulation.run(Access.user().orgId(),id);
    }

    @GetMapping("/runs/{id}/assignments")
    Map<String,String> assignments(@PathVariable String id) {
        var map=new HashMap<String,String>();
        data.jdbc.query("""
                SELECT a.asset_id,a.remediation_id FROM eam_simulation_assignment a JOIN eam_simulation_run r ON r.id=a.run_id
                WHERE r.org_id=? AND r.id=?
                """,(rs,n)->map.put(rs.getString(1),rs.getString(2)),Access.user().orgId(),id);
        return map;
    }

    @PostMapping("/runs/{id}/assignments")
    @Transactional
    public Map<String,String> assign(@PathVariable String id,@RequestBody Assignment body) {
        Access.require("ADMIN","DESIGNER");
        var assessment=lock(id).result().assessment();
        if (assessment==null || body.due()==null || body.due().isBefore(LocalDate.now()) || owners().stream().noneMatch(o -> o.id().equals(body.owner())))
            throw error(BAD_REQUEST,"请检查风险、责任人和截止日期");
        var risk=assessment.findings().stream().filter(f -> f.assetId().equals(body.assetId()) && f.score()>=50).findFirst()
                .orElseThrow(() -> error(BAD_REQUEST,"只能对较大或重大风险派单"));
        if (!assignments(id).containsKey(body.assetId())) {
            String task=catalog.assign(id,risk.assetId(),"仿真整改 · "+risk.name(),risk.level(),String.join("；",risk.hazards()),
                    text(body.action(),"措施",500),body.owner(),body.due());
            data.jdbc.update("INSERT INTO eam_simulation_assignment(run_id,asset_id,remediation_id) VALUES(?,?,?)",id,risk.assetId(),task);
            data.audit(Access.user(),"SIMULATION_ASSIGNED","SIMULATION",id,Map.of("task",task));
        }
        return assignments(id);
    }

    @PostMapping("/runs/{id}/select")
    @Transactional
    public void select(@PathVariable String id,@RequestBody Selection body) {
        Access.require("ADMIN","DESIGNER");
        var actor=Access.user(); var run=lock(id); var assessment=run.result().assessment();
        if (assessment==null || body.runs()==null || body.runs().size()>20 || new HashSet<>(body.runs()).size()<2 || !body.runs().contains(id) || run.caseId()!=null)
            throw error(BAD_REQUEST,"请选择至少两个新方案");
        var plan=assessment.plan();
        var summary=new StringJoiner("\n");
        for (String other : new LinkedHashSet<>(body.runs())) {
            var item=simulation.run(actor.orgId(),other); var a=item.result().assessment();
            if (a==null || item.result().truncated() || !run.baselineId().equals(item.baselineId()) || item.maxDepth()!=run.maxDepth()
                    || !plan.requirement().equals(a.plan().requirement())) throw error(BAD_REQUEST,"请使用同需求、同基线、同深度的完整结果");
            summary.add(item.scenario()+"（"+other+"）最高 "+a.findings().get(0).score()+" 分，影响 "+item.affectedCount()+" 项，停机 "+a.plan().downtime()+" 分钟，"+a.plan().effort()+" 人时，运维压力"+a.plan().pressure());
        }
        String changeId=resourceId(body.changeId(),"changeId");
        one(data.jdbc.queryForList("SELECT id FROM eam_change WHERE org_id=? AND id=? FOR UPDATE",String.class,actor.orgId(),changeId),"工单");
        var change=governance.change(actor,changeId);
        if (!Governance.PENDING_REVIEW.equals(change.status()) || !run.baselineId().equals(change.baseBaselineId())
                || !Objects.equals(plan.projectId(),change.projectId()) || plan.targets().stream().noneMatch(t -> t.assetId().equals(change.assetId())))
            throw error(CONFLICT,"请选择同项目、同基线、匹配目标的待审工单");
        data.jdbc.update("DELETE FROM eam_simulation_selection WHERE change_id=? AND change_round<>?",changeId,change.round());
        if (!data.jdbc.queryForList("SELECT run_id FROM eam_simulation_selection WHERE change_id=? OR run_id=?",changeId,id).isEmpty()) throw error(CONFLICT,"工单或方案已绑定");
        data.jdbc.update("INSERT INTO eam_simulation_selection(change_id,run_id,change_round,actor_id,selected_at) VALUES(?,?,?,?,?)",changeId,id,change.round(),actor.id(),now());
        summary.add("优选 "+run.scenario()+" · "+text(body.reason(),"优选理由",500));
        data.jdbc.update("UPDATE eam_simulation_run SET comparison_json=?,report_revision=report_revision+1 WHERE id=?",summary.toString(),id);
        data.audit(actor,"SIMULATION_SELECTED","SIMULATION",id,Map.of("change",changeId,"round",change.round()));
    }

    @PostMapping("/runs/{id}/archive")
    @Transactional
    public Simulation.Run archive(@PathVariable String id,@RequestBody Evidence body) {
        Access.require("ADMIN","DESIGNER");
        var run=lock(id);
        if (run.caseId()!=null) return run;
        var actor=Access.user();
        var existing=bindings().stream().filter(b -> b.runId().equals(id)).findFirst();
        if (existing.isEmpty() && body.changeId()!=null) {
            var change=governance.change(actor,resourceId(body.changeId(),"changeId"));
            var assessment=run.result().assessment();
            boolean matches=assessment==null ? run.assetId().equals(change.assetId()) :
                    Objects.equals(assessment.plan().projectId(),change.projectId()) && assessment.plan().targets().stream().anyMatch(t -> t.assetId().equals(change.assetId()));
            if (!matches || !"RELEASED".equals(change.status()) || !run.baselineId().equals(change.baseBaselineId()))
                throw error(CONFLICT,"验收工单必须已发布且匹配推演基线、项目和目标");
            if (!data.jdbc.queryForList("SELECT run_id FROM eam_simulation_selection WHERE change_id=? OR run_id=?",change.id(),id).isEmpty())
                throw error(CONFLICT,"工单或方案已有关联记录");
            data.jdbc.update("INSERT INTO eam_simulation_selection(change_id,run_id,change_round,actor_id,selected_at) VALUES(?,?,?,?,?)",change.id(),id,change.round(),actor.id(),now());
            existing=Optional.of(new Binding(id,change.id(),change.status(),change.round()));
        }
        var binding=existing.filter(b -> "RELEASED".equals(b.status())).orElseThrow(() -> error(CONFLICT,"仅可归档关联变更已发布的方案"));
        String proof=text(body.evidence(),"实施凭据及复盘",1500);
        String caseId=catalog.archive(id,run.scenario(),run.baselineId(),run.result().algorithmVersion(),"变更 "+binding.changeId()+" · "+proof);
        data.jdbc.update("UPDATE eam_simulation_run SET case_id=?,report_revision=report_revision+1 WHERE id=?",caseId,id);
        data.audit(Access.user(),"SIMULATION_ARCHIVED","SIMULATION",id,Map.of("caseId",caseId));
        return simulation.run(Access.user().orgId(),id);
    }
}
