package com.eam.core;

import com.eam.security.Access.CurrentUser;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.stereotype.Service;
import static com.eam.core.CoreData.*;
import static org.springframework.http.HttpStatus.*;

@Service
class ApprovalInbox {
    private final CoreData db;
    private final GovernanceReview review;
    private final Modeling modeling;
    ApprovalInbox(CoreData db, GovernanceReview review, Modeling modeling) {
        this.db=db; this.review=review; this.modeling=modeling;
    }
    static final List<String> REVIEW=List.of("COMMENT","APPROVE","RETURN");
    static final List<String> ROUTE=List.of("COMMENT","APPROVE","RETURN","TRANSFER");
    static final List<String> COMMENT=List.of("COMMENT");
    static final List<String> NONE=List.of();
    record Ticket(String key,String id,String type,String title,String state,String status,String domain,
                  String author,OffsetDateTime createdAt,OffsetDateTime dueAt,String link,String round,
                  String assignee,List<String> actions,boolean mine,String summary) {
        String source() { return key.substring(0,key.indexOf(':')); }
        String version() { return key.substring(key.lastIndexOf(':')+1); }
    }
    Ticket find(CurrentUser actor,String key) {
        if (key==null || key.length()>300) throw error(BAD_REQUEST,"工单编号无效");
        return list(actor).stream().filter(t->key.equals(t.key())).findFirst()
                .orElseThrow(()->error(CONFLICT,"工单不可见或已更新，请刷新"));
    }
    List<Ticket> list(CurrentUser a) {
        var result=new ArrayList<Ticket>();
        changes(a,result);
        imports(a,result,false);
        imports(a,result,true);
        catalog(a,result,"projects","立项","/projects");
        catalog(a,result,"retirements","退役","/governance?tab=retirements");
        catalog(a,result,"remediations","整改验收","/governance?tab=remediations");
        tasks(a,result);
        requests(a,result);
        result.sort(Comparator.comparing(Ticket::createdAt,Comparator.nullsLast(Comparator.reverseOrder())));
        return result;
    }
    private void changes(CurrentUser a,List<Ticket> out) {
        var linked=new HashSet<String>();
        var domains=new HashMap<String,String>();
        db.jdbc.query("""
            SELECT c.id,d.domain FROM eam_change c JOIN eam_draft d ON d.id=c.draft_id AND d.org_id=c.org_id
            WHERE c.org_id=? AND (c.author_id=? OR ?=TRUE)
            """,r->{ domains.put(r.getString(1),r.getString(2)); },a.orgId(),a.id(),Governance.canReadAll(a));
        for (var c:review.changes(a)) {
            linked.add(c.draftId());
            boolean mine=a.id().equals(c.authorId());
            if (!mine && !Governance.canReadAll(a)) continue;
            boolean pending="PENDING_REVIEW".equals(c.status());
            var steps=pending?review.steps(a.orgId(),c.id(),c.round()):List.<GovernanceReview.Step>of();
            var next=steps.stream().filter(s->s.decidedAt()==null).findFirst();
            boolean eligible=pending && !mine && "REVIEWER".equals(a.role()) &&
                    (steps.isEmpty() || next.filter(s->a.id().equals(s.reviewerId())).isPresent());
            String domain=domains.get(c.id());
            String prefix=c.id()+":"+c.round()+":"+next.map(GovernanceReview.Step::position).orElse(0)+":"+c.status();
            String link="/governance?change="+c.id();
            boolean released="RELEASED".equals(c.status());
            boolean publication=released || Set.of("PENDING_RELEASE","RELEASE_FAILED").contains(c.status());
            String state=publication?"已办结":pending?"待处理":"驳回";
            out.add(new Ticket("CHANGE:"+prefix,c.id(),"变更",c.name(),state,c.status(),domain,c.author(),c.createdAt(),null,link,
                    String.valueOf(c.round()),next.map(GovernanceReview.Step::name).orElse(null),eligible?REVIEW:NONE,mine,c.reason()));
            if (publication) out.add(new Ticket("BASELINE:"+prefix,c.id(),"基线发布",c.name(),released?"已办结":"待处理",c.status(),domain,
                    c.author(),c.createdAt(),null,link,String.valueOf(c.round()),null,NONE,mine,c.baselineId()));
        }
        for (var d:modeling.drafts(a)) if ("DRAFT".equals(d.status()) && !linked.contains(d.id()))
            out.add(new Ticket("DRAFT:"+d.id()+":"+d.revision(),d.id(),"变更",d.name(),"草稿",d.status(),d.domain(),a.displayName(),
                    d.updatedAt(),null,"/modeling",null,null,NONE,true,d.code()));
    }
    private void imports(CurrentUser a,List<Ticket> out,boolean er) {
        String table=er?"eam_er_import":"eam_import_batch";
        String projection=er?"b.round_number,b.snapshot_digest,b.card_count,b.edge_count":"s.round_number,s.digest,b.item_count,b.link_count";
        String join=er?"":" LEFT JOIN eam_batch_submission s ON s.org_id=b.org_id AND s.batch_id=b.id AND s.round_number="+
                "(SELECT MAX(x.round_number) FROM eam_batch_submission x WHERE x.org_id=b.org_id AND x.batch_id=b.id) ";
        String sql="SELECT b.id,b.source_set,b.state,b.creator_id,u.display_name,b.created_at,b.issue_count,b.package_version,"+projection+
                " FROM "+table+" b "+join+" LEFT JOIN eam_user u ON u.org_id=b.org_id AND u.id=b.creator_id "+
                "WHERE b.org_id=? AND (b.creator_id=? OR ?=TRUE) AND b.state IN ('IN_REVIEW','RETURNED','PUBLISHED','DRAFT')";
        if ("VIEWER".equals(a.role())) sql+=" AND b.state='PUBLISHED'";
        out.addAll(db.jdbc.query(sql,(r,i)->{
            String id=r.getString(1), status=r.getString(3), digest=r.getString(10);
            boolean mine=a.id().equals(r.getString(4));
            String state=switch(status) {case "PUBLISHED"->"已办结";case "RETURNED"->"驳回";case "DRAFT"->"草稿";default->"待处理";};
            boolean eligible=!mine && "REVIEWER".equals(a.role()) && "IN_REVIEW".equals(status) && digest!=null && !digest.isBlank();
            return new Ticket((er?"ER:":"IMPORT:")+id+":"+status+":"+r.getInt(9)+":"+digest,id,er?"ER 导入":"导入",
                    r.getString(2)+" "+Objects.toString(r.getString(8),""),state,status,er?"DATA":null,r.getString(5),
                    r.getObject(6,OffsetDateTime.class),null,(er?"/er?tab=batches&batch=":"/imports?batch=")+id,r.getString(9),null,
                    eligible?REVIEW:NONE,mine,r.getInt(11)+" 项 / "+r.getInt(12)+" 关系 / "+r.getInt(7)+" 问题");
        },a.orgId(),a.id(),Governance.canReadAll(a)));
    }
    private void catalog(CurrentUser a,List<Ticket> out,String collection,String label,String link) {
        boolean project="projects".equals(collection);
        String table=project?"eam_project":"eam_operation";
        String sql="""
            SELECT p.*,last_event.action,app.actor_id,app.actor_name,app.occurred_at FROM %s p
            LEFT JOIN eam_catalog_audit last_event ON last_event.org_id=p.org_id AND last_event.collection=?
              AND last_event.record_id=p.id AND last_event.revision=p.revision
            LEFT JOIN eam_catalog_audit app ON app.org_id=p.org_id AND app.collection=? AND app.record_id=p.id
              AND app.revision=(SELECT MAX(h.revision) FROM eam_catalog_audit h WHERE h.org_id=p.org_id AND h.collection=?
              AND h.record_id=p.id AND h.action IN ('create','submit','submit_pre_review','submit_verification'))
            WHERE p.org_id=? %s
            """.formatted(table,project?"":"AND p.collection=?");
        var params=new ArrayList<>(List.of(collection,collection,collection,a.orgId()));
        if (!project) params.add(collection);
        db.jdbc.query(sql,r->{
            String id=r.getString("id"), status=r.getString("status"), action=r.getString("action");
            boolean mine=a.id().equals(r.getString("actor_id"));
            if (!mine && !Governance.canReadAll(a)) return;
            String state=Objects.toString(action,"").startsWith("return")?"驳回":switch(status) {
                case "PRE_REVIEW","IN_REVIEW","PENDING_VERIFICATION" -> "待处理";
                case "DRAFT" -> "草稿";
                case "APPROVED","EXECUTED","CLOSED","PRE_REVIEW_APPROVED","IMPLEMENTING","GO_LIVE_REVIEW","GO_LIVE_APPROVED","LIVE","CLOSEOUT_REVIEW" -> "已办结";
                default -> null;
            };
            if (state==null) return;
            var data=db.node(r.getString("data_json"));
            out.add(new Ticket(collection+":"+id+":"+r.getLong("revision"),id,label,r.getString("name"),state,status,
                    data.path("businessDomain").asText(null),r.getString("actor_name"),r.getObject("occurred_at",OffsetDateTime.class),null,
                    link,null,null,"待处理".equals(state) && !mine && Governance.canReadAll(a)?COMMENT:NONE,mine,r.getString("description")));
        },params.toArray());
    }
    private void tasks(CurrentUser a,List<Ticket> out) {
        db.jdbc.query("""
            SELECT t.*,u.display_name,asset.domain,v.asset_name,
              (SELECT COUNT(*) FROM eam_audit h WHERE h.org_id=t.org_id AND h.entity_id=t.id AND h.entity_type='MONITOR' AND h.action='TASK_SUBMIT') AS submissions
            FROM eam_monitor_task t JOIN eam_asset asset ON asset.org_id=t.org_id AND asset.id=t.asset_id
            JOIN eam_asset_version v ON v.org_id=t.org_id AND v.asset_id=t.asset_id AND v.version_number=t.version_number
            LEFT JOIN eam_user u ON u.org_id=t.org_id AND u.id=t.assignee
            WHERE t.org_id=? AND (t.assignee=? OR ?=TRUE) AND t.state IN ('VERIFY','DONE','WORKING')
            """,r->{
            String id=r.getString("id"), status=r.getString("state");
            int n=r.getInt("submissions");
            if (n==0 && "WORKING".equals(status)) return;
            boolean mine=a.id().equals(r.getString("assignee"));
            String state="VERIFY".equals(status)?"待处理":"DONE".equals(status)?"已办结":"驳回";
            out.add(new Ticket("TASK:"+id+":"+status+":"+n,id,"整改复核",r.getString("asset_name"),state,status,r.getString("domain"),
                    r.getString("display_name"),r.getObject("created_at",OffsetDateTime.class),r.getObject("due_at",OffsetDateTime.class),
                    "/governance?tab=remediations",String.valueOf(n),null,!mine && Governance.canReadAll(a) && "VERIFY".equals(status)?REVIEW:NONE,mine,r.getString("issue")));
        },a.orgId(),a.id(),Governance.canReadAll(a));
    }
    private void requests(CurrentUser a,List<Ticket> out) {
        out.addAll(db.jdbc.query("""
            SELECT q.*,u.display_name,v.display_name AS recipient FROM eam_approval_request q
            JOIN eam_user u ON u.id=q.applicant_id AND u.org_id=q.org_id
            LEFT JOIN eam_user v ON v.id=q.assignee_id AND v.org_id=q.org_id
            WHERE q.org_id=? AND (q.applicant_id=? OR (?=TRUE AND q.state<>'DRAFT'))
            """,(r,i)->{
            String id=r.getString("id"), kind=r.getString("kind"), status=r.getString("state"), owner=r.getString("assignee_id");
            boolean mine=a.id().equals(r.getString("applicant_id"));
            boolean eligible=!mine && "ADMIN".equals(a.role()) && "PENDING".equals(status) && (owner==null || owner.equals(a.id()));
            String state=switch(status) {case "APPROVED"->"已办结";case "RETURNED"->"驳回";case "DRAFT"->"草稿";default->"待处理";};
            return new Ticket(kind+":"+id+":"+r.getInt("revision"),id,"ACCESS".equals(kind)?"跨组织资产查阅":"账号调整",r.getString("subject"),
                    state,status,null,r.getString("display_name"),r.getObject("created_at",OffsetDateTime.class),null,null,null,r.getString("recipient"),
                    eligible?ROUTE:NONE,mine,r.getString("reason"));
        },a.orgId(),a.id(),"ADMIN".equals(a.role())));
    }
}
