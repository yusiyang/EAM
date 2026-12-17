package com.eam.core;

import com.eam.core.ApprovalInbox.Ticket;
import com.eam.security.Access.CurrentUser;
import com.eam.support.AttachmentController;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.zip.*;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import static com.eam.core.CoreData.*;
import static org.springframework.http.HttpStatus.*;

@Service
class ApprovalEvidence {
    private final CoreData db;
    private final GovernanceReview review;
    private final ImportService imports;
    private final ErImportService er;
    private final AttachmentController attachments;
    ApprovalEvidence(CoreData db,GovernanceReview review,ImportService imports,ErImportService er,AttachmentController attachments) {
        this.db=db; this.review=review; this.imports=imports; this.er=er; this.attachments=attachments;
    }
    record Event(OffsetDateTime at,String actor,String action,String comment) {}
    record Difference(String field,JsonNode before,JsonNode after) {}
    record Impact(String direction,String name,String relation) {}
    record Detail(String description,List<String> attachments,List<String> drawings,List<Difference> diff,List<Impact> impact,List<Event> history) {}

    Detail detail(CurrentUser a,Ticket t,Bundle bundle) {
        var d=new Detail(t.summary(),new ArrayList<>(),new ArrayList<>(),new ArrayList<>(),new ArrayList<>(),new ArrayList<>());
        String org=a.orgId(),id=t.id();
        switch(t.source()) {
            case "CHANGE","BASELINE" -> change(a,t,d,bundle);
            case "IMPORT","ER" -> batch(a,t,d,bundle);
            case "retirements","projects","remediations" -> {
                events(d,"SELECT occurred_at,actor_name,action,comment_text FROM eam_catalog_audit WHERE org_id=? AND collection=? AND record_id=?",org,t.source(),id);
                if ("projects".equals(t.source())) projectFiles(org,id,d,bundle);
                if ("retirements".equals(t.source())) {
                    String data=db.jdbc.queryForObject("SELECT data_json FROM eam_operation WHERE org_id=? AND id=? AND collection='retirements'",String.class,org,id);
                    graph(org,db.node(data).path("assetId").asText(),d);
                }
            }
            case "TASK" -> {
                graph(org,db.jdbc.queryForObject("SELECT asset_id FROM eam_monitor_task WHERE org_id=? AND id=?",String.class,org,id),d);
                db.jdbc.query("""
                    SELECT h.occurred_at,u.display_name,h.action,h.details_json FROM eam_audit h LEFT JOIN eam_user u ON h.actor_id=u.id AND h.org_id=u.org_id
                    WHERE h.org_id=? AND h.entity_type='MONITOR' AND h.entity_id=?
                    """,r->{ d.history.add(new Event(r.getObject(1,OffsetDateTime.class),r.getString(2),r.getString(3),
                        db.node(r.getString(4)).path("operation").path("note").asText(""))); },org,id);
            }
        }
        db.jdbc.query("""
            SELECT e.recorded_at,e.actor_name,e.operation,e.opinion,e.recipient_id FROM eam_approval_event e
            WHERE e.org_id=? AND e.source_kind=? AND e.source_id=?
              AND (e.source_kind NOT IN ('TASK','IMPORT','ER') OR e.operation='COMMENT')
            """,r->{
                String recipient=r.getString(5);
                d.history.add(new Event(r.getObject(1,OffsetDateTime.class),r.getString(2),r.getString(3),r.getString(4)+(recipient==null?"":" → "+recipient)));
            },org,t.source(),id);
        d.history.sort(Comparator.comparing(Event::at));
        return d;
    }
    private void events(Detail d,String sql,Object... args) {
        d.history.addAll(db.jdbc.query(sql,(r,i)->new Event(r.getObject(1,OffsetDateTime.class),r.getString(2),r.getString(3),r.getString(4)),args));
    }
    private void graph(String org,String asset,Detail d) {
        String baseline=db.baseline(org,false);
        if (baseline==null) return;
        var graph=db.graph(org,baseline);
        var names=new HashMap<String,String>();
        graph.nodes().forEach(n->names.put(n.id(),n.name()));
        for (var e:graph.edges()) {
            if (asset.equals(e.sourceId())) d.impact.add(new Impact("下游",names.getOrDefault(e.targetId(),e.targetId()),e.type()));
            if (asset.equals(e.targetId())) d.impact.add(new Impact("上游",names.getOrDefault(e.sourceId(),e.sourceId()),e.type()));
        }
    }
    private void change(CurrentUser a,Ticket t,Detail d,Bundle bundle) {
        var c=review.change(a,t.id());
        if (!a.id().equals(c.authorId()) && !Governance.canReadAll(a)) throw error(FORBIDDEN,"无权查看材料");
        if (!String.valueOf(c.round()).equals(t.round()) || !c.status().equals(t.status())) throw error(CONFLICT,"变更已更新");
        for (var round:c.rounds()) {
            String prefix="第 "+round.round()+" 轮 ";
            d.history.add(new Event(round.submittedAt(),c.author(),prefix+"提交",round.reason()));
            for (var s:review.steps(a.orgId(),c.id(),round.round())) if (s.decidedAt()!=null)
                d.history.add(new Event(s.decidedAt(),s.name(),prefix+"节点 "+s.position()+" 同意",s.opinion()));
            var decision=round.review();
            if (decision!=null) d.history.add(new Event(decision.decidedAt(),decision.reviewer(),prefix+decision.decision(),decision.comment()));
        }
        events(d,"""
            SELECT h.occurred_at,u.display_name,h.action,h.entity_id FROM eam_audit h
            LEFT JOIN eam_user u ON u.org_id=h.org_id AND u.id=h.actor_id
            WHERE h.org_id=? AND ((h.entity_type='CHANGE' AND h.entity_id=? AND h.action IN ('RELEASE_FAILED','RELEASE_CONFLICT'))
                OR (h.entity_type='BASELINE' AND h.entity_id=? AND h.action='BASELINE_PUBLISHED'))
            """,a.orgId(),c.id(),c.baselineId());
        JsonNode before=db.json.valueToTree(c.previousVersion()),after=db.json.valueToTree(c.snapshot());
        var fields=new LinkedHashSet<String>();
        before.fieldNames().forEachRemaining(fields::add); after.fieldNames().forEachRemaining(fields::add);
        for (String field:fields) if (!Objects.equals(before.get(field),after.get(field)))
            d.diff.add(new Difference(field,before.get(field),after.get(field)));
        if (c.impact()!=null) for (String phase:List.of("before","proposed")) {
            for (var item:c.impact().path(phase).path("impactedAssets")) {
                var path=item.path("path");
                String direction="OUTBOUND".equals(path.path(0).path("direction").asText())?"下游":"上游";
                var types=new StringJoiner(" → ");
                path.forEach(step->types.add(step.path("type").asText()));
                d.impact.add(new Impact((phase.equals("before")?"变更前 · ":"变更后 · ")+direction,item.path("name").asText(),types.toString()));
            }
        }
        db.jdbc.query("SELECT filename,payload,round_number FROM eam_governance_file WHERE org_id=? AND change_id=? ORDER BY round_number,id",r->{
            String name="R"+r.getInt(3)+"-"+r.getString(1),content=r.getString(2);
            d.attachments.add(name);
            if (bundle!=null) bundle.add(name,new ByteArrayInputStream(Base64.getDecoder().decode(content)));
            else if (r.getInt(3)==c.round() && (content.startsWith("iVBORw0KGgo") || content.startsWith("/9j/")))
                d.drawings.add("data:image/"+(content.startsWith("/9j/")?"jpeg":"png")+";base64,"+content);
        },a.orgId(),c.id());
    }
    private void projectFiles(String org,String project,Detail d,Bundle bundle) {
        for (String payload:db.jdbc.queryForList("SELECT payload_json FROM eam_project_detail WHERE org_id=? AND project_id=? AND kind='FILE'",String.class,org,project)) {
            String file=db.node(payload).path("fileId").asText();
            AttachmentController.Attachment info;
            try { info=attachments.get(file); }
            catch (ResponseStatusException ex) { if (ex.getStatusCode().value()==404) continue; throw ex; }
            d.attachments.add(info.fileName());
            if (bundle!=null) try {
                bundle.add(info.fileName(),Objects.requireNonNull(attachments.download(file).getBody()).getInputStream());
            } catch (IOException ex) { throw error(CONFLICT,"项目附件读取失败"); }
        }
    }
    private void batch(CurrentUser a,Ticket t,Detail d,Bundle bundle) {
        boolean isEr=t.source().equals("ER");
        String reviews=isEr?"eam_er_review":"eam_batch_review",files=isEr?"eam_er_file":"eam_source_file";
        events(d,"SELECT h.created_at,u.display_name,h.decision,h.comment FROM "+reviews+" h LEFT JOIN eam_user u ON u.id=h.reviewer_id AND u.org_id=h.org_id WHERE h.org_id=? AND h.batch_id=?",a.orgId(),t.id());
        db.jdbc.query("SELECT id,file_name FROM "+files+" WHERE org_id=? AND batch_id=? ORDER BY id",r->{
            String file=r.getString(1),name=r.getString(2);
            d.attachments.add(name);
            if (bundle!=null) try {
                var path=isEr?er.downloadFile(a,t.id(),file).path():imports.downloadFile(a,t.id(),file).path();
                bundle.add(name,Files.newInputStream(path));
            } catch (IOException ex) { throw error(CONFLICT,"源文件读取失败"); }
        },a.orgId(),t.id());
    }
    byte[] archive(CurrentUser a,List<Ticket> tickets) {
        var bytes=new ByteArrayOutputStream();
        try (var zip=new ZipOutputStream(bytes,StandardCharsets.UTF_8)) {
            var bundle=new Bundle(zip);
            for (var t:tickets) {
                bundle.folder++;
                var d=detail(a,t,bundle);
                String json=db.encode(Map.of("ticket",t,"detail",d));
                bundle.add("审批记录.json",new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
            }
        } catch (IOException ex) { throw error(CONFLICT,"压缩失败"); }
        return bytes.toByteArray();
    }
    static class Bundle {
        final ZipOutputStream zip;
        int folder,sequence;
        long remaining=64L*1024*1024;
        Bundle(ZipOutputStream zip) { this.zip=zip; }
        void add(String name,InputStream stream) {
            try (stream) {
                String safe=name.replaceAll("[\\p{Cntrl}\\\\/:*?\"<>|]","_");
                zip.putNextEntry(new ZipEntry(folder+"/"+(++sequence)+"-"+safe));
                byte[] buf=new byte[16384];
                for (int n;(n=stream.read(buf))!=-1;) {
                    remaining-=n;
                    if (remaining<0) throw error(PAYLOAD_TOO_LARGE,"导出内容超过 64 MB，请分批或从原流程下载");
                    zip.write(buf,0,n);
                }
                zip.closeEntry();
            } catch (IOException ex) { throw error(CONFLICT,"附件导出失败"); }
        }
    }
}
