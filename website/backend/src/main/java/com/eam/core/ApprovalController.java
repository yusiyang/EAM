package com.eam.core;

import com.eam.core.ApprovalInbox.Ticket;
import com.eam.security.Access;
import com.eam.security.Access.CurrentUser;
import java.util.*;
import org.springframework.http.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import static com.eam.core.CoreData.*;
import static org.springframework.http.HttpStatus.*;

@RestController
@RequestMapping("/api/v1/approvals")
class ApprovalController {
    private final CoreData db;
    private final ApprovalInbox inbox;
    private final ApprovalEvidence evidence;
    private final GovernanceReview review;
    private final GovernanceMonitor monitor;
    private final ImportService imports;
    private final ErImportService er;
    private final TransactionTemplate tx;

    ApprovalController(CoreData db,ApprovalInbox inbox,ApprovalEvidence evidence,GovernanceReview review,
                       GovernanceMonitor monitor,ImportService imports,ErImportService er,TransactionTemplate tx) {
        this.db=db; this.inbox=inbox; this.evidence=evidence; this.review=review; this.monitor=monitor;
        this.imports=imports; this.er=er; this.tx=tx;
    }
    record Action(String key,String action,String comment,String target) {}
    record Selection(List<String> keys) {}
    record Request(String kind,String subject,String reason,boolean draft) {}

    @GetMapping
    List<Ticket> list() { return inbox.list(Access.user()); }

    @PostMapping("/detail")
    ApprovalEvidence.Detail detail(@RequestBody Action input) {
        var a=Access.user();
        return evidence.detail(a,inbox.find(a,input.key()),null);
    }

    @PostMapping(value="/export",produces="application/zip")
    ResponseEntity<byte[]> export(@RequestBody Selection input) {
        var a=Access.user();
        if (input.keys()==null || input.keys().isEmpty() || input.keys().size()>100) throw error(BAD_REQUEST,"请选择 1 至 100 条工单");
        var keys=new LinkedHashSet<>(input.keys());
        var tickets=inbox.list(a).stream().filter(t->keys.contains(t.key())).toList();
        if (tickets.size()!=keys.size()) throw error(CONFLICT,"部分工单不可见或已更新，请刷新");
        byte[] zip=evidence.archive(a,tickets);
        db.audit(a,"APPROVAL_EXPORT","APPROVAL",id(),Map.of("keys",keys));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=approvals.zip").body(zip);
    }

    // An approval records consent only. Account and organisation access remain under the original security controls.
    @PostMapping("/requests")
    Map<String,String> create(@RequestBody Request input) {
        var a=Access.user();
        if (!"ACCESS".equals(input.kind()) && !"ACCOUNT".equals(input.kind())) throw error(BAD_REQUEST,"未知申请类型");
        String subject=text(input.subject(),"subject",200),reason=text(input.reason(),"reason",2000),id=id();
        return tx.execute(status->{
            db.jdbc.update("""
                INSERT INTO eam_approval_request(id,org_id,kind,applicant_id,subject,reason,state,revision,created_at)
                VALUES(?,?,?,?,?,?,?,1,?)
                """,id,a.orgId(),input.kind(),a.id(),subject,reason,input.draft()?"DRAFT":"PENDING",now());
            record(a,input.kind(),id,input.kind()+":"+id+":1",input.draft()?"DRAFT":"SUBMIT",reason,null);
            return Map.of("id",id);
        });
    }

    @PostMapping("/action")
    @ResponseStatus(NO_CONTENT)
    void action(@RequestBody Action input) {
        var a=Access.user();
        String op=text(input.action(),"action",16);
        String note=Set.of("APPROVE","SUBMIT").contains(op) && (input.comment()==null || input.comment().isBlank())?"":text(input.comment(),"comment",1000);
        // Governance commits review and publication separately, including its own immutable review/audit records.
        var ticket=inbox.find(a,input.key());
        if ("CHANGE".equals(ticket.source()) && ("APPROVE".equals(op) || "RETURN".equals(op))) {
            if (!ticket.actions().contains(op)) throw error(FORBIDDEN,"无权办理当前节点");
            Access.require("REVIEWER");
            review.decide(a,ticket.id(),new Governance.Decide(op,note,Integer.valueOf(ticket.round())));
            return;
        }
        tx.executeWithoutResult(status->{
            db.baseline(a.orgId(),true);
            var t=inbox.find(a,input.key());
            boolean ownDraft=t.mine() && "DRAFT".equals(t.status()) && Set.of("ACCOUNT","ACCESS").contains(t.source()) && "SUBMIT".equals(op);
            if (!ownDraft && !t.actions().contains(op)) throw error(FORBIDDEN,"无权办理当前节点");
            String target=null;
            if (!"COMMENT".equals(op)) switch(t.source()) {
                case "IMPORT","ER" -> {
                    Access.require("REVIEWER");
                    if ("IMPORT".equals(t.source())) imports.review(a,t.id(),new ImportService.ReviewRequest(op,note,t.version()));
                    else er.review(a,t.id(),Map.of("decision",op,"comment",note,"digest",t.version()));
                }
                case "TASK" -> monitor.update(t.id(),new GovernanceMonitor.Update("APPROVE".equals(op)?"CLOSE":"RETURN",note,null));
                case "ACCOUNT","ACCESS" -> {
                    if (!ownDraft) Access.require("ADMIN");
                    if ("TRANSFER".equals(op)) {
                        target=one(db.jdbc.queryForList("""
                            SELECT u.id FROM eam_user u JOIN eam_approval_request q ON q.org_id=u.org_id
                            WHERE q.org_id=? AND q.id=? AND u.active AND u.role='ADMIN' AND u.username=?
                            AND u.id<>? AND u.id<>q.applicant_id
                            """,String.class,a.orgId(),t.id(),text(input.target(),"target",128),a.id()),"接收人");
                    }
                    String next=switch(op) {
                        case "SUBMIT","TRANSFER" -> "PENDING";
                        case "APPROVE" -> "APPROVED";
                        case "RETURN" -> "RETURNED";
                        default -> throw error(BAD_REQUEST,"未知操作");
                    };
                    if (db.jdbc.update("""
                        UPDATE eam_approval_request SET state=?,assignee_id=?,revision=revision+1
                        WHERE org_id=? AND id=? AND revision=? AND state=?
                        """,next,target,a.orgId(),t.id(),Integer.valueOf(t.version()),t.status())!=1) throw error(CONFLICT,"申请已更新");
                }
                default -> throw error(FORBIDDEN,"请从原流程办理");
            }
            record(a,t.source(),t.id(),t.key(),op,note,target);
        });
    }
    private void record(CurrentUser a,String source,String id,String key,String action,String note,String target) {
        db.jdbc.update("""
            INSERT INTO eam_approval_event(id,org_id,source_kind,source_id,ticket_key,actor_id,actor_name,operation,opinion,recipient_id,recorded_at)
            VALUES(?,?,?,?,?,?,?,?,?,?,?)
            """,id(),a.orgId(),source,id,key,a.id(),a.displayName(),action,note,target,now());
        db.audit(a,"APPROVAL_"+action,"APPROVAL",id,Map.of("ticket",key,"target",Objects.toString(target,"")));
    }
}
