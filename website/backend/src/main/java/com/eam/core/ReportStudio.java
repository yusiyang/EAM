package com.eam.core;

import com.eam.catalog.ReportRemediation;
import com.eam.security.Access;
import java.io.IOException;
import java.time.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static com.eam.core.ReportDelivery.*;
import static com.eam.core.ReportFiles.*;
import static com.eam.core.ReportSheets.*;

@RestController
@RequestMapping("/api/v1/reporting/studio")
class ReportStudio {
    private final CoreData db;
    private final ReportSheets sheets;
    private final ReportFiles files;
    private final ReportDelivery delivery;
    private final ReportRemediation remediation;
    ReportStudio(CoreData db,ReportSheets sheets,ReportFiles files,ReportDelivery delivery,ReportRemediation remediation) {
        this.db=db;this.sheets=sheets;this.files=files;this.delivery=delivery;this.remediation=remediation;
    }
    @PostMapping("/preview")
    Sheet preview(@RequestBody Filter filter) {
        check(TYPES.contains(filter.kind()) && (filter.start()==null || filter.end()==null || !filter.start().isAfter(filter.end())));
        return sheets.read(Access.user(),filter);
    }
    static ResponseEntity<byte[]> file(byte[] bytes) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_OCTET_STREAM).body(bytes);
    }
    @PostMapping("/export/{format}")
    ResponseEntity<byte[]> export(@PathVariable("format") String format,@RequestBody Filter filter) throws IOException {
        var sheet=preview(filter);var bytes=encode(sheet,format);
        db.audit(Access.user(),"REPORT_EXPORT","REPORT",filter.kind(),Map.of("format",format,"rows",sheet.rows().size(),"baseline",Objects.toString(sheet.baseline(),"")));
        return file(bytes);
    }
    record ExportLog(String kind,int rows) {}
    @PostMapping("/analysis-export")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void analysisExport(@RequestBody ExportLog log) {
        check(Set.of("projects","risks").contains(log.kind()) && log.rows()>=0);
        db.audit(Access.user(),"REPORT_EXPORT","REPORT",log.kind(),Map.of("format","csv","rows",log.rows(),"scope","analysis"));
    }
    @PostMapping("/health")
    @Transactional
    public Map<String,Integer> health(@RequestBody Set<String> ids) {
        Access.require("ADMIN","DESIGNER");int count=0;
        var sheet=sheets.read(Access.user(),new Filter("health",null,null,"",""));
        for(var row:sheet.rows()) if(ids.contains(row.get(10)) && row.get(3).equals("高危") && remediation.assign(row.get(10),row.get(0),row.get(2),LocalDate.now(ZONE).plusDays(7)))count++;
        return Map.of("created",count);
    }
    record Person(String id,String name,String role,String department,boolean email) {}
    record Log(String id,String name,String channel,String recipient,Instant requested,Instant generated,Instant opened,String state,int attempts,String fault,String format) {}
    @GetMapping("/settings")
    Map<String,Object> settings() {
        var a=Access.user();
        var people=editor(a)?delivery.users(a.orgId()).stream().map(u->new Person(u.id(),u.displayName(),u.role(),delivery.department(u),delivery.mailReady(u))).toList():List.of();
        var logs=delivery.history(a).stream().map(e->new Log(e.id(),e.spec().name(),e.channel(),e.recipient(),e.requested(),e.generated(),e.opened(),e.state(),e.attempts(),e.fault(),e.spec().format())).toList();
        return Map.of("departments",editor(a)?delivery.departments(a):Map.of(),"boards",delivery.list(a,Board.class),"plans",delivery.list(a,Plan.class),"people",people,"logs",logs);
    }
    @PostMapping("/board") @Transactional
    public Map<String,String> board(@RequestBody Design<Board> design) {return Map.of("id",delivery.save(Access.user(),design));}
    @PostMapping("/image")
    ResponseEntity<byte[]> image(@RequestBody Board board,@RequestParam(name="tile",defaultValue="false") boolean tile) throws IOException {
        var a=Access.user();var bytes=files.png(a,board,null,null,tile);
        if(!tile)db.audit(a,"REPORT_EXPORT","REPORT","board",Map.of("format","png"));
        return file(bytes);
    }
    @PostMapping("/plan") @Transactional
    public Map<String,String> plan(@RequestBody Design<Plan> design) {return Map.of("id",delivery.save(Access.user(),design));}
    @PostMapping("/dispatch/{id}") @Transactional
    public Map<String,String> dispatch(@PathVariable("id") String id) {
        Access.require("ADMIN","DESIGNER");var a=Access.user();
        var plan=delivery.list(a,Plan.class).stream().filter(p->p.id().equals(id)).findFirst().orElseThrow(()->new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND)).spec();
        check(plan.enabled());delivery.validatePlan(a,plan);delivery.enqueue(a,id,plan,ZonedDateTime.now(ZONE));
        db.audit(a,"REPORT_DISPATCH","REPORT",id,Map.of());return Map.of("id",id);
    }
    @PostMapping("/open/{id}")
    ResponseEntity<byte[]> open(@PathVariable("id") String id) throws IOException {return file(delivery.open(Access.user(),id));}
}
