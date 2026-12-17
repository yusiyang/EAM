package com.eam.core;

import static com.eam.core.CoreData.*;
import static org.springframework.http.HttpStatus.*;

import com.eam.security.Access.CurrentUser;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Also guards submissions and decisions from the original modeling and workbench endpoints. */
@Service
@Primary
class GovernanceReview extends Governance {
    private final CoreData db;
    private final TransactionTemplate tx;
    private final int minimum;

    GovernanceReview(CoreData db, Modeling modeling, Simulation simulation, Releases releases,
                     TransactionTemplate tx, @Value("${eam.governance.minimum-reviewers:1}") int minimum) {
        super(db, modeling, simulation, releases, tx);
        this.db = db;
        this.tx = tx;
        this.minimum = Math.max(1, minimum);
    }

    record Person(String id, String name) {}
    record Step(int position, String reviewerId, String name, String opinion, OffsetDateTime decidedAt) {}
    record Evidence(String name, String content) {}

    List<Person> reviewers(CurrentUser actor) {
        return db.jdbc.query("""
            SELECT id, display_name FROM eam_user WHERE org_id=? AND active AND role='REVIEWER'
            AND id<>? ORDER BY username
            """, (r,i) -> new Person(r.getString(1),r.getString(2)), actor.orgId(),actor.id());
    }

    List<Step> steps(String org, String change, int round) {
        return db.jdbc.query("""
            SELECT p.step_no,p.reviewer_id,u.display_name,s.opinion,s.decided_at FROM eam_review_route p
            JOIN eam_user u ON u.id=p.reviewer_id AND u.org_id=p.org_id
            LEFT JOIN eam_review_step s ON s.org_id=p.org_id AND s.change_id=p.change_id
                AND s.step_no=p.step_no AND s.round_number=?
            WHERE p.org_id=? AND p.change_id=? ORDER BY p.step_no
            """, (r,i) -> new Step(r.getInt(1),r.getString(2),r.getString(3),r.getString(4),
                r.getObject(5,OffsetDateTime.class)), round,org,change);
    }

    @Override Change submit(CurrentUser actor, Submit request) {
        return apply(actor, request, null, null);
    }

    Change apply(CurrentUser actor, Submit request, List<String> route, Evidence file) {
        return tx.execute(status -> {
            String org = actor.orgId();
            db.baseline(org,true);
            var change = super.submit(actor,request);
            if (!steps(org,change.id(),1).isEmpty()) return change;
            if (change.round()!=1 || !PENDING_REVIEW.equals(change.status())) return change;
            var eligible = reviewers(actor).stream().map(Person::id).toList();
            int count = Math.max(minimum, Math.min(2,eligible.size()));
            var ids = route == null ? eligible.stream().limit(count).toList() : route;
            if (ids.size()<count || !eligible.containsAll(ids) || new HashSet<>(ids).size()!=ids.size())
                throw error(UNPROCESSABLE_ENTITY,"审批节点不足、重复或审批账号不可用，至少需要 " + count + " 人");
            for (int i=0;i<ids.size();i++) db.jdbc.update("INSERT INTO eam_review_route VALUES (?,?,?,?)",
                    org,change.id(),i+1,ids.get(i));
            db.audit(actor,"CHANGE_ROUTED","CHANGE",change.id(),Map.of("reviewers",ids));
            attach(actor,change,file);
            return change;
        });
    }

    Evidence validateFile(Evidence file) {
        String name = text(file.name(),"filename",240);
        String content = text(file.content(),"file",2800000);
        if (!name.matches("(?i)[^/\\\\\\p{Cntrl}]+\\.(pdf|png|jpe?g)") || !content.matches("[a-zA-Z0-9+/]+={0,2}"))
            throw error(BAD_REQUEST,"请上传 PDF、PNG 或 JPEG 文件");
        byte[] bytes;
        try { bytes = Base64.getDecoder().decode(content); }
        catch (IllegalArgumentException ex) { throw error(BAD_REQUEST,"文件编码错误"); }
        if (bytes.length>2097152 || !(content.startsWith("JVBERi0") || content.startsWith("iVBORw0KGgo") || content.startsWith("/9j/")))
            throw error(BAD_REQUEST,"文件格式不符或超过 2 MB");
        return new Evidence(name,content);
    }

    void attach(CurrentUser actor, Change change, Evidence file) {
        if (file==null) return;
        var checked=validateFile(file);
        String name=checked.name(),content=checked.content();
        db.jdbc.update("INSERT INTO eam_governance_file VALUES (?,?,?,?,?,?,?)",id(), actor.orgId(),change.id(),
                change.round(),actor.id(),name,content);
        db.audit(actor,"CHANGE_EVIDENCE","CHANGE",change.id(),Map.of("round",change.round(),"filename",name));
    }

    @Override Change decide(CurrentUser actor,String id,Decide request) {
        if (!"REVIEWER".equals(actor.role())) throw error(FORBIDDEN,"需要评审权限");
        // Lock in the same order as publication. Only the last approval reaches the release queue.
        var decision = tx.execute(status -> {
            db.baseline(actor.orgId(),true);
            var change = change(actor,id);
            var steps = steps(actor.orgId(),id,change.round());
            if (steps.isEmpty()) return request; // pre-migration round
            if (change.authorId().equals(actor.id())) throw error(FORBIDDEN,"不可自审");
            if (request.round()==null ? change.round()!=1 : request.round()!=change.round()) throw error(CONFLICT,"请确认最新轮次");
            var next = steps.stream().filter(s -> s.decidedAt()==null).findFirst().orElseThrow();
            if (!next.reviewerId().equals(actor.id())) throw error(FORBIDDEN,"请按审批顺序处理");
            if (!PENDING_REVIEW.equals(change.status()) || !"APPROVE".equals(request.decision()) || next.position()==steps.size())
                return new Decide(request.decision(),request.comment(),change.round());
            String opinion = text(request.comment(),"comment",2000);
            db.jdbc.update("INSERT INTO eam_review_step VALUES (?,?,?,?,?,?)",actor.orgId(),id,change.round(),next.position(),opinion,now());
            db.audit(actor,"CHANGE_STEP_APPROVED","CHANGE",id,Map.of("round",change.round(),"step",next.position(),"comment",opinion));
            return null;
        });
        return decision==null ? change(actor,id) : super.decide(actor,id,decision);
    }
}
