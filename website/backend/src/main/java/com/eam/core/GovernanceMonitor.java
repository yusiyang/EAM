package com.eam.core;

import static com.eam.core.CoreData.*;
import static org.springframework.http.HttpStatus.*;

import com.eam.security.Access;
import com.eam.security.Access.CurrentUser;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@EnableScheduling
@RequestMapping("/api/v1/governance/monitor")
class GovernanceMonitor {
    private static final org.slf4j.Logger logger=org.slf4j.LoggerFactory.getLogger(GovernanceMonitor.class);
    private final CoreData db;
    private final TransactionTemplate tx;
    private final int days;
    private final int deadline;

    GovernanceMonitor(CoreData db, TransactionTemplate tx, @Value("${eam.governance.freshness-days:90}") int days,
                      @Value("${eam.governance.task-days:7}") int deadline) {
        this.db=db;
        this.tx=tx;
        this.days=Math.max(1,days);
        this.deadline=Math.max(1,deadline);
    }

    record Finding(String assetId, int version, String code, String name, String domain, String type,
                   String owner, String kind, String issue) {}
    record Run(String id, String baseline, String actor, OffsetDateTime started, OffsetDateTime finished,
               String state, int total, int processed, int failed) {}
    record Task(String id, String assetId, String name, String code, int version, String kind, String issue,
                String owner, String assignee, String assignedName, String state, String note,
                OffsetDateTime created, OffsetDateTime due, OffsetDateTime reminded) {}
    record Update(String action, String note, String assignee) {}

    @Scheduled(cron="${eam.governance.cron:0 0 2 * * *}")
    void scheduled() {
        for (String org: db.jdbc.queryForList("SELECT org_id FROM eam_org_scope WHERE current_baseline_id IS NOT NULL",String.class)) {
            try { scan(org,null); }
            catch (RuntimeException ex) { logger.error("Governance scan failed for {}",org,ex); }
        }
    }

    @PostMapping("/runs")
    Map<String,String> manual() {
        Access.require("ADMIN","REVIEWER","DESIGNER");
        return Map.of("id",scan(Access.user().orgId(),Access.user()));
    }

    String scan(String org, CurrentUser actor) {
        String run=id();
        String baseline=tx.execute(status -> {
            String current=db.baseline(org,true);
            if (current==null) throw error(CONFLICT,"尚无已发布基线");
            db.jdbc.update("UPDATE eam_monitor_run SET state='FAILED',finished_at=? WHERE org_id=? AND state='RUNNING' AND started_at<?",now(),org,now().minusHours(4));
            if (db.jdbc.queryForObject("SELECT COUNT(*) FROM eam_monitor_run WHERE org_id=? AND state='RUNNING'",Integer.class,org)>0)
                throw error(CONFLICT,"当前机构已有巡检任务运行中");
            db.jdbc.update("""
                INSERT INTO eam_monitor_run(id,org_id,baseline_id,actor_id,started_at,total,state)
                SELECT ?,?,?,?,?,COUNT(*),'RUNNING' FROM eam_baseline_member WHERE org_id=? AND baseline_id=?
                """,run,org,current,actor==null?null:actor.id(),now(),org,current);
            if (actor!=null) db.audit(actor,"MONITOR_STARTED","MONITOR",run,Map.of("baseline",current));
            return current;
        });
        try {
            var graph=db.graph(org,baseline);
            var links=new HashMap<String,List<Relation>>();
            db.jdbc.query("""
                SELECT r.source_id,r.target_id,r.relation_type FROM eam_relation_version r JOIN eam_baseline_member m
                ON r.org_id=m.org_id AND r.source_id=m.asset_id AND r.source_version=m.version_number
                WHERE m.org_id=? AND m.baseline_id=?
                """,r -> { links.computeIfAbsent(r.getString(1),k->new ArrayList<>()).add(new Relation(r.getString(2),r.getString(3))); },org,baseline);
            var findings=new ArrayList<Finding>();
            int processed=0;
            var cutoff=now().minusDays(days);
            for (var a: graph.nodes()) {
                var relations=links.getOrDefault(a.id(),List.of());
                try {
                    ModelRules.validate(new Modeling.DraftRow(null,a.id(),null,a.version(),baseline,0,a.domain(),a.type(),
                            a.code(),a.name(),a.attributes(),relations,a.status(),a.updatedAt()),graph,null);
                } catch (ResponseStatusException ex) {
                    if (ex.getStatusCode().value()!=422) throw ex;
                    findings.add(finding(a,"RULE",ex.getReason()));
                }
                if (!a.updatedAt().isAfter(cutoff)) findings.add(finding(a,"STALE","当前版本已满 "+days+" 天未更新"));
                if (++processed%100==0) db.jdbc.update("UPDATE eam_monitor_run SET processed=? WHERE id=?",processed,run);
            }
            tx.executeWithoutResult(status -> {
                boolean current=baseline.equals(db.baseline(org,true));
                long failed=findings.stream().filter(f->f.kind.equals("RULE")).count();
                if (db.jdbc.update("""
                    UPDATE eam_monitor_run SET state=?,processed=total,finished_at=?,findings=?,failed=? WHERE id=? AND state='RUNNING'
                    """,current?"DONE":"SUPERSEDED",now(),db.encode(findings),failed,run)!=1) throw error(CONFLICT,"巡检已失效");
                if (!current) return;
                for (var f:findings) dispatch(org,f);
                db.jdbc.update("""
                    INSERT INTO eam_inbox(org_id,user_id,message_key,category,title,destination,urgent,occurred_at)
                    SELECT t.org_id,t.assignee,concat('monitor:',t.id,':',?), 'OVERDUE',concat('整改逾期 · ',a.code),
                        '/governance?tab=remediations',true,CURRENT_TIMESTAMP
                    FROM eam_monitor_task t JOIN eam_asset a ON a.org_id=t.org_id AND a.id=t.asset_id
                    WHERE t.org_id=? AND t.assignee IS NOT NULL AND t.state<>'DONE' AND t.due_at<=?
                        AND (t.reminded_at IS NULL OR t.reminded_at<?)
                    """,run,org,now(),now().minusDays(1));
                db.jdbc.update("""
                    UPDATE eam_monitor_task SET reminded_at=? WHERE org_id=? AND state<>'DONE' AND due_at<=?
                    AND (reminded_at IS NULL OR reminded_at<?)
                    """,now(),org,now(),now().minusDays(1));
            });
            return run;
        } catch (RuntimeException ex) {
            db.jdbc.update("UPDATE eam_monitor_run SET state='FAILED',finished_at=? WHERE id=? AND state='RUNNING'",now(),run);
            throw ex;
        }
    }

    private Finding finding(Asset a,String kind,String issue) {
        return new Finding(a.id(),a.version(),a.code(),a.name(),a.domain(),a.type(),
                a.attributes().path("owner").asText("").strip(),kind,issue);
    }

    private String dispatch(String org, Finding f) {
        var open=db.jdbc.queryForList("SELECT id FROM eam_monitor_task WHERE org_id=? AND asset_id=? AND kind=? AND state<>'DONE'",String.class,org,f.assetId,f.kind);
        if (!open.isEmpty()) return open.get(0);
        var owners=db.jdbc.queryForList("""
            SELECT id FROM eam_user WHERE org_id=? AND active AND role IN ('ADMIN','DESIGNER') AND (id=? OR username=? OR display_name=?)
            """,String.class,org,f.owner,f.owner,f.owner);
        String task=id();
        db.jdbc.update("""
            INSERT INTO eam_monitor_task(id,org_id,asset_id,version_number,kind,issue,owner_name,assignee,state,created_at,due_at)
            VALUES(?,?,?,?,?,?,?,?,'OPEN',?,?)
            """,task,org,f.assetId,f.version,f.kind,f.issue,f.owner.substring(0,Math.min(240,f.owner.length())),
                !f.owner.isBlank() && owners.size()==1 ? owners.get(0):null,now(),now().plusDays(deadline));
        return task;
    }

    @GetMapping("/runs")
    List<Run> history() {
        return db.jdbc.query("""
            SELECT r.*,u.display_name FROM eam_monitor_run r LEFT JOIN eam_user u ON u.id=r.actor_id
            WHERE r.org_id=? ORDER BY started_at DESC
            """,(r,i)->new Run(r.getString("id"),r.getString("baseline_id"),r.getString("display_name"),
                r.getObject("started_at",OffsetDateTime.class),r.getObject("finished_at",OffsetDateTime.class),r.getString("state"),
                r.getInt("total"),r.getInt("processed"),r.getInt("failed")),Access.user().orgId());
    }

    @GetMapping("/runs/{id}")
    Object findings(@PathVariable String id) {
        return one(db.jdbc.query("SELECT findings FROM eam_monitor_run WHERE org_id=? AND id=? AND findings IS NOT NULL",
                (r,i)->db.node(r.getString(1)),Access.user().orgId(),id),"Run");
    }

    @GetMapping("/tasks")
    Map<String,Object> tasks() {
        var actor=Access.user();
        var tasks=db.jdbc.query("""
            SELECT t.*,v.asset_name,a.code,u.display_name FROM eam_monitor_task t
            JOIN eam_asset a ON a.org_id=t.org_id AND a.id=t.asset_id
            JOIN eam_asset_version v ON v.org_id=t.org_id AND v.asset_id=t.asset_id AND v.version_number=t.version_number
            LEFT JOIN eam_user u ON u.id=t.assignee WHERE t.org_id=? ORDER BY t.created_at DESC
            """,(r,i)->new Task(r.getString("id"),r.getString("asset_id"),r.getString("asset_name"),r.getString("code"),
                r.getInt("version_number"),r.getString("kind"),r.getString("issue"),r.getString("owner_name"),r.getString("assignee"),
                r.getString("display_name"),r.getString("state"),r.getString("note"),r.getObject("created_at",OffsetDateTime.class),
                r.getObject("due_at",OffsetDateTime.class),r.getObject("reminded_at",OffsetDateTime.class)),actor.orgId());
        var people=db.jdbc.query("SELECT id,display_name FROM eam_user WHERE org_id=? AND active AND role IN ('ADMIN','DESIGNER') ORDER BY username",
                (r,i)->new GovernanceReview.Person(r.getString(1),r.getString(2)),actor.orgId());
        return Map.of("tasks",tasks,"people",Governance.canReadAll(actor)?people:List.of(),"days",days);
    }

    @PostMapping("/stale/{asset}")
    Map<String,String> stale(@PathVariable String asset) {
        Access.require("ADMIN","REVIEWER");
        var actor=Access.user();
        return tx.execute(status -> {
            var org=actor.orgId();
            var baseline=db.baseline(org,true);
            var a=db.currentAsset(org,asset);
            if (a.updatedAt().isAfter(now().minusDays(days)) || db.jdbc.queryForObject("SELECT COUNT(*) FROM eam_baseline_member WHERE org_id=? AND baseline_id=? AND asset_id=? AND version_number=?",Integer.class,org,baseline,asset,a.version())!=1)
                throw error(CONFLICT,"版本未到期或不在当前基线中");
            var id=dispatch(org,finding(a,"STALE","当前版本已满 "+days+" 天未更新"));
            db.audit(actor,"TASK_DISPATCH","MONITOR",id,Map.of("assetId",asset));
            return Map.of("id",id);
        });
    }

    @PostMapping("/tasks/{id}")
    Map<String,String> update(@PathVariable String id,@RequestBody Update update) {
        var actor=Access.user();
        var org=actor.orgId();
        return tx.execute(status -> {
            String baseline=db.baseline(org,true);
            var row=one(db.jdbc.queryForList("SELECT * FROM eam_monitor_task WHERE org_id=? AND id=? AND state<>'DONE' FOR UPDATE",org,id),"Task");
            var state=row.get("state");
            var assigned=row.get("assignee");
            if ("ASSIGN".equals(update.action)) {
                Access.require("ADMIN","REVIEWER");
                if (!"OPEN".equals(state) || db.jdbc.update("""
                    UPDATE eam_monitor_task SET assignee=? WHERE id=? AND EXISTS
                    (SELECT 1 FROM eam_user WHERE id=? AND org_id=? AND active AND role IN ('ADMIN','DESIGNER'))
                    """,update.assignee,id,update.assignee,org)!=1) throw error(CONFLICT,"无法分派");
            } else {
                String note=text(update.note,"note",2000);
                String next;
                if ("VERIFY".equals(state)) {
                    Access.require("ADMIN","REVIEWER");
                    if (actor.id().equals(assigned)) throw error(FORBIDDEN,"不可自验");
                    if ("RETURN".equals(update.action)) next="WORKING";
                    else if ("CLOSE".equals(update.action)) {
                        String asset=(String)row.get("asset_id");
                        var a=db.currentAsset(org,asset);
                        var graph=db.graph(org,baseline);
                        if (graph.nodes().stream().noneMatch(n->n.id().equals(asset) && n.version()==a.version())) throw error(CONFLICT,"请核查当前基线");
                        if ("STALE".equals(row.get("kind"))) {
                            if (!a.updatedAt().isAfter(now().minusDays(days))) throw error(UNPROCESSABLE_ENTITY,"当前版本仍已过期");
                        } else ModelRules.validate(new Modeling.DraftRow(null,asset,null,a.version(),baseline,0,a.domain(),a.type(),a.code(),a.name(),a.attributes(),db.relations(org,asset,a.version()),a.status(),a.updatedAt()),graph,null);
                        next="DONE";
                    } else throw error(CONFLICT,"等待复核");
                } else {
                    Access.require("ADMIN","DESIGNER");
                    if (!actor.id().equals(assigned)) throw error(FORBIDDEN,"仅责任人可处理");
                    if ("OPEN".equals(state) && "START".equals(update.action)) next="WORKING";
                    else if ("WORKING".equals(state) && "SUBMIT".equals(update.action)) next="VERIFY";
                    else throw error(CONFLICT,"任务状态已变化");
                }
                db.jdbc.update("UPDATE eam_monitor_task SET state=?,note=? WHERE org_id=? AND id=?",next,note,org,id);
            }
            db.audit(actor,"TASK_"+update.action,"MONITOR",id,Map.of("assetId",row.get("asset_id"),"operation",update));
            return Map.of("id",id);
        });
    }
}
