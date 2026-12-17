package com.eam.core;

import static com.eam.core.CoreData.*;
import static org.springframework.http.HttpStatus.*;

import com.eam.security.Access;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/governance/desk")
class GovernanceDesk {
    private final CoreData db;
    private final GovernanceReview review;
    private final Modeling modeling;
    private final Releases releases;

    GovernanceDesk(CoreData db, GovernanceReview review, Modeling modeling, Releases releases) {
        this.db=db;
        this.review=review;
        this.modeling=modeling;
        this.releases=releases;
    }

    record Application(Governance.Submit request,List<String> reviewers,GovernanceReview.Evidence file) {}
    record FileInfo(String id,String name,String author) {}
    record Restore(String assetId,int version,String reason) {}
    record Comparison(String from,String to) {}

    @GetMapping("/reviewers")
    List<GovernanceReview.Person> people() {
        Access.require("ADMIN","DESIGNER");
        return review.reviewers(Access.user());
    }

    @PostMapping("/applications")
    Governance.Change apply(@RequestBody Application application) {
        Access.require("ADMIN","DESIGNER");
        if (application.request==null || application.reviewers==null) throw error(BAD_REQUEST,"请选择草稿和审批人");
        return review.apply(Access.user(),application.request,application.reviewers,application.file);
    }

    @GetMapping("/changes/{id}/{round}")
    Map<String,Object> route(@PathVariable String id,@PathVariable int round) {
        var actor=Access.user();
        var change=review.change(actor,id);
        if (change.rounds().stream().noneMatch(r->r.round()==round)) throw error(NOT_FOUND,"轮次不存在");
        var files=db.jdbc.query("""
            SELECT f.id,f.filename,u.display_name FROM eam_governance_file f JOIN eam_user u ON f.author_id=u.id
            WHERE f.org_id=? AND f.change_id=? AND f.round_number=?
            """,(r,i)->new FileInfo(r.getString(1),r.getString(2),r.getString(3)),actor.orgId(),id,round);
        boolean internal=Governance.canReadAll(actor)||actor.id().equals(change.authorId());
        return Map.of("steps",review.steps(actor.orgId(),id,round),"files",internal?files:List.of());
    }

    @PostMapping("/changes/{id}/{round}")
    @Transactional
    public Map<String,Integer> attach(@PathVariable String id,@PathVariable int round,@RequestBody GovernanceReview.Evidence file) {
        var actor=Access.user();
        db.baseline(actor.orgId(),true);
        var c=review.change(actor,id);
        if (!actor.id().equals(c.authorId()) && !"REVIEWER".equals(actor.role())) throw error(FORBIDDEN,"无权上传");
        if (c.round()!=round || !Governance.PENDING_REVIEW.equals(c.status()) || review.steps(actor.orgId(),id,round).stream().anyMatch(s->s.decidedAt()!=null))
            throw error(CONFLICT,"本轮材料已锁定");
        review.attach(actor,c,file);
        return Map.of("round",round);
    }

    @GetMapping("/retirements/{id}")
    List<FileInfo> materials(@PathVariable String id) {
        Access.require("ADMIN","DESIGNER","REVIEWER");
        var actor=Access.user();
        return db.jdbc.query("""
            SELECT f.id,f.filename,u.display_name,f.revision FROM eam_disposition_file f JOIN eam_user u ON f.author_id=u.id
            WHERE f.org_id=? AND f.operation_id=? AND (f.author_id=? OR ?=TRUE) ORDER BY f.revision DESC
            """,(r,i)->new FileInfo(r.getString(1),r.getString(2),r.getString(3)+" · 修订 "+r.getLong(4)),
            actor.orgId(),id,actor.id(),Governance.canReadAll(actor));
    }

    @PostMapping("/retirements/{operation}/{revision}")
    @Transactional
    public Map<String,String> material(@PathVariable String operation,@PathVariable long revision,@RequestBody GovernanceReview.Evidence file) {
        Access.require("ADMIN","DESIGNER","REVIEWER");
        var actor=Access.user();
        String state=one(db.jdbc.queryForList("SELECT status FROM eam_operation WHERE org_id=? AND id=? AND collection='retirements' AND revision=? FOR UPDATE",
                String.class,actor.orgId(),operation,revision),"Disposition");
        if ("DRAFT".equals(state)) Access.require("ADMIN","DESIGNER");
        else if ("IN_REVIEW".equals(state) || "APPROVED".equals(state)) Access.require("ADMIN","REVIEWER");
        else throw error(CONFLICT,"已完成的处置不可追加材料");
        var checked=review.validateFile(file);
        String fileId=id();
        db.jdbc.update("INSERT INTO eam_disposition_file VALUES (?,?,?,?,?,?,?)",fileId,actor.orgId(),operation,revision,actor.id(),checked.name(),checked.content());
        db.audit(actor,"RETIREMENT_EVIDENCE","RETIREMENT",operation,Map.of("revision",revision,"filename",checked.name(),"fileId",fileId));
        return Map.of("id",fileId);
    }

    @GetMapping("/retirements/files/{id}")
    GovernanceReview.Evidence dispositionFile(@PathVariable String id) {
        Access.require("ADMIN","DESIGNER","REVIEWER");
        var actor=Access.user();
        return one(db.jdbc.query("SELECT filename,payload FROM eam_disposition_file WHERE org_id=? AND id=? AND (author_id=? OR ?=TRUE)",
            (r,i)->new GovernanceReview.Evidence(r.getString(1),r.getString(2)),actor.orgId(),id,actor.id(),Governance.canReadAll(actor)),"Evidence");
    }

    @GetMapping("/files/{id}")
    GovernanceReview.Evidence download(@PathVariable String id) {
        var actor=Access.user();
        return one(db.jdbc.query("""
            SELECT f.filename,f.payload FROM eam_governance_file f JOIN eam_change c ON c.org_id=f.org_id AND c.id=f.change_id
            WHERE f.org_id=? AND f.id=? AND (c.author_id=? OR ?=TRUE)
            """,(r,i)->new GovernanceReview.Evidence(r.getString(1),r.getString(2)),actor.orgId(),id,actor.id(),Governance.canReadAll(actor)),"Evidence");
    }

    record Compared(Releases.Baseline baseline, Map<String,List<Relation>> before, Map<String,List<Relation>> after) {}

    private Map<String,List<Relation>> links(String org,String baseline) {
        var result=new HashMap<String,List<Relation>>();
        db.jdbc.query("""
            SELECT r.* FROM eam_relation_version r JOIN eam_baseline_member m ON r.org_id=m.org_id
            AND r.source_id=m.asset_id AND r.source_version=m.version_number WHERE m.org_id=? AND m.baseline_id=?
            ORDER BY r.source_id,r.target_id,r.relation_type,r.relation_key
            """,r->{ result.computeIfAbsent(r.getString("source_id"),k->new ArrayList<>()).add(new Relation(
                r.getString("target_id"),r.getString("relation_type"),r.getString("relation_key"),r.getString("source_relation_id"),
                r.getString("relation_name"),r.getString("raw_type"),r.getString("metadata_json"))); },org,baseline);
        return result;
    }

    @PostMapping("/compare")
    Compared compare(@RequestBody Comparison request) {
        var actor=Access.user();
        var from=releases.baseline(actor.orgId(),request.from);
        if (from.id().equals(request.to) || db.jdbc.queryForObject("SELECT COUNT(*) FROM eam_baseline WHERE org_id=? AND id=?",Integer.class,actor.orgId(),request.to)!=1)
            throw error(BAD_REQUEST,"请选择两份不同的基线");
        db.audit(actor,"VERSION_COMPARE","BASELINE",request.to,request);
        return new Compared(from,links(actor.orgId(),from.id()),links(actor.orgId(),request.to));
    }

    record History(String id,String code,String status,int assetVersion,OffsetDateTime publishedAt,String author,String reason) {}

    @GetMapping("/assets/{id}/history")
    List<History> history(@PathVariable String id) {
        var org=Access.user().orgId();
        return db.jdbc.query("""
            SELECT m.baseline_id,b.sequence_number,m.version_number,v.created_at,u.display_name,c.reason,a.current_version
            FROM eam_baseline_member m JOIN eam_baseline b ON b.org_id=m.org_id AND b.id=m.baseline_id
            JOIN eam_asset a ON a.org_id=m.org_id AND a.id=m.asset_id
            JOIN eam_asset_version v ON v.org_id=m.org_id AND v.asset_id=m.asset_id AND v.version_number=m.version_number
            LEFT JOIN eam_change c ON c.org_id=m.org_id AND c.baseline_id=m.baseline_id
            LEFT JOIN eam_user u ON u.id=c.author_id
            WHERE m.org_id=? AND m.asset_id=? AND NOT EXISTS (
                SELECT 1 FROM eam_baseline_member p WHERE p.org_id=m.org_id AND p.baseline_id=b.previous_id
                AND p.asset_id=m.asset_id AND p.version_number=m.version_number)
            ORDER BY m.version_number DESC
            """,(r,i)->new History(r.getString(1),"BL-"+r.getInt(2),r.getInt(3)==r.getInt(7)?"ACTIVE":"HISTORICAL",
                r.getInt(3),r.getObject(4,OffsetDateTime.class),r.getString(5),r.getString(6)),org,id);
    }

    @PostMapping("/restore")
    @Transactional
    public Modeling.Draft restore(@RequestBody Restore request) {
        Access.require("ADMIN","DESIGNER");
        var actor=Access.user();
        String org=actor.orgId();
        String baseline=db.baseline(org,true);
        String reason=text(request.reason,"reason",2000);
        var asset=db.currentAsset(org,request.assetId);
        if (request.version>=asset.version() || db.jdbc.queryForObject("SELECT COUNT(*) FROM eam_baseline_member WHERE org_id=? AND baseline_id=? AND asset_id=? AND version_number=?",Integer.class,org,baseline,asset.id(),asset.version())!=1)
            throw error(CONFLICT,"仅可从当前基线资产的历史版本创建回滚草稿");
        var draft=modeling.create(actor,new Modeling.NewDraft(asset.id(),null,null,null,null,null,request.version));
        db.audit(actor,"ROLLBACK_REQUESTED","DRAFT",draft.id(),Map.of("assetId",asset.id(),"from",asset.version(),"to",request.version,"reason",reason));
        return draft;
    }

    @GetMapping("/audit")
    List<Audit> audit() {
        var actor=Access.user();
        var rows=new ArrayList<>(db.jdbc.query("""
            SELECT a.*,u.display_name FROM eam_audit a JOIN eam_user u ON u.id=a.actor_id
            LEFT JOIN eam_change c ON c.org_id=a.org_id AND c.id=a.entity_id AND a.entity_type='CHANGE'
            WHERE a.org_id=? AND (a.entity_type='BASELINE' OR (a.entity_type IN ('DRAFT','CHANGE','MONITOR','RETIREMENT')
            AND (?=TRUE OR c.author_id=? OR a.actor_id=?)))
            """,(r,i)->new Audit(r.getString("id"),r.getString("action"),r.getString("entity_type"),r.getString("entity_id"),
                r.getString("display_name"),r.getString("actor_id"),r.getObject("occurred_at",OffsetDateTime.class),db.node(r.getString("details_json"))),
                actor.orgId(),Governance.canReadAll(actor),actor.id(),actor.id()));
        rows.addAll(db.jdbc.query("""
            SELECT * FROM eam_catalog_audit WHERE org_id=? AND collection='retirements' AND (?=TRUE OR actor_id=?)
            """,(r,i)->new Audit("retire-"+r.getString("record_id")+"-"+r.getInt("revision"),"RETIREMENT_"+r.getString("action"),"RETIREMENT",
                r.getString("record_id"),r.getString("actor_name"),r.getString("actor_id"),r.getObject("occurred_at",OffsetDateTime.class),
                db.json.createObjectNode().put("comment",r.getString("comment_text")).put("evidence",r.getString("evidence_json")).put("after",r.getString("after_json"))),
                actor.orgId(),Governance.canReadAll(actor),actor.id()));
        rows.sort(Comparator.comparing(Audit::createdAt).reversed());
        return rows;
    }
}
