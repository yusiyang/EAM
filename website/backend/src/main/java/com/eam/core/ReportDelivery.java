package com.eam.core;

import com.eam.security.Access.CurrentUser;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import static com.eam.core.ReportFiles.*;
import static com.eam.core.ReportSheets.ZONE;

@Service
class ReportDelivery {
    record Plan(String name,String kind,String board,String format,String frequency,String period,LocalTime time,
                LocalTime quietStart,LocalTime quietEnd,Set<String> recipients,Set<String> whitelist,Set<String> channels,boolean enabled) {}
    record Design<T>(String id,int revision,T spec,Instant nextAt) {}
    record Event(String id,String plan,String recipient,String role,String channel,Instant requested,Instant generated,
                 Instant opened,String state,int attempts,String fault,Plan spec) {}
    private final CoreData db;
    private final JdbcTemplate jdbc;
    private final ReportSheets sheets;
    private final ReportFiles files;
    private final TransactionTemplate tx;
    private final Environment env;
    ReportDelivery(CoreData db, ReportSheets sheets,ReportFiles files,TransactionTemplate tx,Environment env) {
        this.db=db;this.jdbc=db.jdbc;this.sheets=sheets;this.files=files;this.tx=tx;this.env=env;
    }
    static boolean editor(CurrentUser a) { return Set.of("ADMIN","DESIGNER").contains(a.role()); }
    static void allow(boolean ok) { if(!ok) throw new ResponseStatusException(HttpStatus.FORBIDDEN); }
    List<CurrentUser> users(String org) {
        return jdbc.query("select id,username,display_name,role from eam_user where active=true and org_id=? order by display_name",
            (rs,i)->new CurrentUser(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),org),org);
    }
    String department(CurrentUser a) {
        return jdbc.queryForList("select content_json from eam_admin_entry where org_id=? and kind='profile' and id=?",String.class,a.orgId(),a.id()).stream()
            .map(s->db.node(s).path("department").asText("")).findFirst().orElse("");
    }
    Map<String,String> departments(CurrentUser a) {
        var result=new LinkedHashMap<String,String>();
        jdbc.query("select id,content_json from eam_admin_entry where org_id=? and kind='department'",rs->{
            var entry=db.node(rs.getString(2));
            if("启用".equals(entry.path("state").asText()))result.put(rs.getString(1),entry.path("name").asText());
        },a.orgId());
        return result;
    }
    static String suffix(String id) {return id.replace('-','_').toUpperCase(Locale.ROOT);}
    boolean visible(CurrentUser a, String owner,Board b) {
        return a.id().equals(owner) || (b.roles().contains(a.role()) && (b.departments().isEmpty() || (b.departments().contains(department(a)) && departments(a).containsKey(department(a)))));
    }
    <T> T parse(String json,Class<T> type) {
        try {return db.json.readValue(json,type);} catch(IOException e) {throw new IllegalStateException("Invalid report definition");}
    }
    static Instant instant(java.sql.ResultSet rs,String key) throws java.sql.SQLException {
        var value=rs.getObject(key,OffsetDateTime.class); return value==null?null:value.toInstant();
    }
    <T> List<Design<T>> list(CurrentUser a,Class<T> type) {
        boolean board=type==Board.class;
        return jdbc.query("select * from eam_report_design where org_id=? and kind=? order by id",(rs,i)->{
            T spec=parse(rs.getString("spec"),type); String owner=rs.getString("owner_id");
            if(board?!visible(a,owner,(Board)spec):!editor(a)||!owner.equals(a.id())) return null;
            return new Design<>(rs.getString("id"),rs.getInt("revision"),spec,instant(rs,"next_at"));
        },a.orgId(),board?"BOARD":"PLAN").stream().filter(Objects::nonNull).toList();
    }
    Board board(CurrentUser actor,String id) {
        return list(actor,Board.class).stream().filter(b->b.id().equals(id)).findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.FORBIDDEN)).spec();
    }
    String save(CurrentUser actor,Design<?> input) {
        allow(editor(actor)); boolean board=input.spec() instanceof Board; String kind=board?"BOARD":"PLAN";
        OffsetDateTime next=null;
        if(board) {
            var b=(Board)input.spec();validate(b);
            check(b.roles()!=null && Set.of("VIEWER","DESIGNER","ADMIN","REVIEWER").containsAll(b.roles()) && b.departments()!=null);
            check(departments(actor).keySet().containsAll(b.departments()));
        } else {
            var p=(Plan)input.spec(); validatePlan(actor,p); if(p.enabled()) next=next(p,ZonedDateTime.now(ZONE)).toOffsetDateTime();
        }
        String id=input.id()==null?CoreData.id():input.id();
        if(input.id()==null) jdbc.update("insert into eam_report_design(id,org_id,owner_id,kind,spec,next_at,revision) values(?,?,?,?,?,?,1)",id,actor.orgId(),actor.id(),kind,db.encode(input.spec()),next);
        else if(jdbc.update("update eam_report_design set spec=?,next_at=?,revision=revision+1 where id=? and org_id=? and owner_id=? and kind=? and revision=?",db.encode(input.spec()),next,id,actor.orgId(),actor.id(),kind,input.revision())!=1) throw new ResponseStatusException(HttpStatus.CONFLICT);
        db.audit(actor,"REPORT_SAVE",kind,id,Map.of("revision",input.revision()+1));return id;
    }
    void validatePlan(CurrentUser a,Plan p) {
        check(p!=null && p.name()!=null&&!p.name().isBlank()&&p.name().length()<=60 && p.time()!=null && p.recipients()!=null && !p.recipients().isEmpty() && p.recipients().size()<=50
            && p.whitelist()!=null && p.whitelist().containsAll(p.recipients()) && p.channels()!=null && !p.channels().isEmpty() && Set.of("IN_APP","EMAIL").containsAll(p.channels())
            && Set.of("DAY","WEEK","MONTH","QUARTER","YEAR").contains(p.frequency()) && Set.of("ALL","DAY","WEEK","MONTH","QUARTER","YEAR").contains(p.period())
            && ((p.quietStart()==null&&p.quietEnd()==null)||(p.quietStart()!=null&&p.quietEnd()!=null&&!p.quietStart().equals(p.quietEnd()))));
        if(p.kind().equals("board")) {check(p.format().equals("png")); if(p.enabled()) board(a,p.board());}
        else check(ReportSheets.TYPES.contains(p.kind()) && Set.of("csv","xlsx").contains(p.format()) && (p.board()==null||p.board().isEmpty()));
        if(!p.enabled()) {
            check(jdbc.queryForList("select id from eam_user where org_id=?",String.class,a.orgId()).containsAll(p.whitelist()));
            if(p.kind().equals("board"))check(p.board()!=null && p.board().matches("[0-9a-fA-F-]{36}"));
            return;
        }
        var people=users(a.orgId());check(people.stream().map(CurrentUser::id).toList().containsAll(p.whitelist()));
        for(var u:people) if(p.recipients().contains(u.id())) {
            if(p.kind().equals("board")) board(u,p.board());
            if(p.channels().contains("EMAIL")) check(mailReady(u));
        }
    }
    static LocalDate start(String period,LocalDate day) {
        return switch(period) {
            case "DAY" -> day;
            case "WEEK" -> day.minusDays(day.getDayOfWeek().getValue()-1);
            case "MONTH" -> day.withDayOfMonth(1);
            case "QUARTER" -> day.withDayOfMonth(1).withMonth(1+3*((day.getMonthValue()-1)/3));
            case "YEAR" -> day.withDayOfYear(1);
            default -> null;
        };
    }
    static ZonedDateTime next(Plan p,ZonedDateTime now) {
        var candidate=start(p.frequency(),now.toLocalDate()).atTime(p.time()).atZone(ZONE);
        if(candidate.isAfter(now))return candidate;
        return switch(p.frequency()) {
            case "DAY" -> candidate.plusDays(1);
            case "WEEK" -> candidate.plusWeeks(1);
            case "MONTH" -> candidate.plusMonths(1);
            case "QUARTER" -> candidate.plusMonths(3);
            default -> candidate.plusYears(1);
        };
    }
    static ZonedDateTime permitted(Plan p,ZonedDateTime now) {
        var from=p.quietStart();var to=p.quietEnd();var t=now.toLocalTime();
        if(from==null)return now;
        boolean overnight=from.isAfter(to);
        if(overnight? !t.isBefore(from)||t.isBefore(to):!t.isBefore(from)&&t.isBefore(to))
            return now.plusDays(overnight&&!t.isBefore(from)?1:0).with(to);
        return now;
    }
    void enqueue(CurrentUser a,String id,Plan p,ZonedDateTime now) {
        var people=users(a.orgId());
        for(String uid:p.recipients())for(String channel:p.channels()) {
            String role=people.stream().filter(u->u.id().equals(uid)).map(CurrentUser::role).findFirst().orElse("INACTIVE");
            jdbc.update("""
                insert into eam_report_delivery(id,plan_id,recipient,recipient_role,channel,requested_at,state,attempts,retry_at,spec)
                values (?,?,?,?,?,?,'WAITING',0,?,?)
                """,CoreData.id(),id,uid,role,channel,now.toOffsetDateTime(),permitted(p,now).toOffsetDateTime(),db.encode(p));
        }
    }
    Event event(java.sql.ResultSet rs,int i) throws java.sql.SQLException {
        return new Event(rs.getString("id"),rs.getString("plan_id"),rs.getString("recipient"),rs.getString("recipient_role"),rs.getString("channel"),instant(rs,"requested_at"),instant(rs,"generated_at"),instant(rs,"opened_at"),rs.getString("state"),rs.getInt("attempts"),rs.getString("fault"),parse(rs.getString("spec"),Plan.class));
    }
    List<Event> history(CurrentUser a) {
        return jdbc.query("""
            select d.* from eam_report_delivery d join eam_report_design p on d.plan_id=p.id
            where p.org_id=? and ((d.recipient=? and d.recipient_role=?) or (p.owner_id=? and ?=true)) order by requested_at desc
            """,this::event,a.orgId(),a.id(),a.role(),a.id(),editor(a));
    }
    Path archive(String id) {return Path.of(env.getProperty("EAM_REPORT_ARCHIVE","data/report-archive"),UUID.fromString(id).toString());}
    byte[] open(CurrentUser a,String id) throws IOException {
        var e=history(a).stream().filter(x->x.id().equals(id)&&x.recipient().equals(a.id())&&x.role().equals(a.role())&&x.state().equals("SENT")).findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.FORBIDDEN));
        if(e.spec().kind().equals("board")) board(a,e.spec().board());
        byte[] file=Files.readAllBytes(archive(id));
        jdbc.update("update eam_report_delivery set opened_at=coalesce(opened_at,current_timestamp) where id=?",id);
        db.audit(a,"REPORT_OPEN","REPORT",id,Map.of());return file;
    }
    String address(CurrentUser a) {return env.getProperty("EAM_REPORT_MAIL_"+suffix(a.id()),"");}
    boolean mailReady(CurrentUser a) {
        return address(a).matches("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+") && !env.getProperty("EAM_REPORT_MAIL_TOKEN","").isBlank()
            && !env.getProperty("EAM_REPORT_MAIL_FROM","").isBlank() && env.getProperty("EAM_REPORT_MAIL_URL","").startsWith("https://");
    }
    void email(CurrentUser a,Event event,byte[] file) throws Exception {
        check(mailReady(a));
        var attachment=Map.of("filename","report."+event.spec().format(),"content",Base64.getEncoder().encodeToString(file));
        var json=db.encode(Map.of("from",env.getRequiredProperty("EAM_REPORT_MAIL_FROM"),"to",List.of(address(a)),"subject",event.spec().name(),"text","架构治理报表已生成。请在平台报表推送台账查阅归档。","attachments",List.of(attachment)));
        var request=HttpRequest.newBuilder(URI.create(env.getRequiredProperty("EAM_REPORT_MAIL_URL"))).timeout(Duration.ofSeconds(20))
            .header("Authorization","Bearer "+env.getRequiredProperty("EAM_REPORT_MAIL_TOKEN")).header("Content-Type","application/json").header("Idempotency-Key",event.id())
            .POST(HttpRequest.BodyPublishers.ofString(json)).build();
        submitMail(request);
    }
    private static final class Gateway {
        static final HttpClient CLIENT=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    }
    void submitMail(HttpRequest request) throws IOException,InterruptedException {
        int status=Gateway.CLIENT.send(request,HttpResponse.BodyHandlers.discarding()).statusCode();
        if(status<200||status>=300) throw new IOException("Gateway declined");
    }
    void process(Event e) {
        var now=ZonedDateTime.now(ZONE); String fault="ACCESS";
        try {
            var config=jdbc.queryForMap("select org_id,owner_id,spec from eam_report_design where id=?",e.plan());
            var current=parse((String)config.get("spec"),Plan.class);var p=e.spec();
            var people=users((String)config.get("org_id"));
            allow(people.stream().anyMatch(u->u.id().equals(config.get("owner_id"))&&editor(u)) && current.enabled() && current.whitelist().contains(e.recipient()) && current.recipients().contains(e.recipient()) && current.channels().contains(e.channel()) && current.kind().equals(p.kind()) && Objects.equals(current.board(),p.board()));
            var a=people.stream().filter(u->u.id().equals(e.recipient()) && u.role().equals(e.role())).findFirst().orElseThrow();
            var board=p.kind().equals("board")?board(a,p.board()):null;
            var sendAt=permitted(current,now);
            if(sendAt.isAfter(now)) {jdbc.update("update eam_report_delivery set state='WAITING',retry_at=? where id=?",sendAt.toOffsetDateTime(),e.id());return;}
            fault="GENERATION";
            var path=archive(e.id());byte[] file;
            if(e.generated()==null) {
                LocalDate date=e.requested().atZone(ZONE).toLocalDate(),from=start(p.period(),date),until=from==null?null:date;
                file=board!=null?files.png(a,board,from,until,false):encode(sheets.read(a,new ReportSheets.Filter(p.kind(),from,until,"","")),p.format());
                Files.createDirectories(path.getParent());Files.write(path,file);
                jdbc.update("update eam_report_delivery set generated_at=current_timestamp where id=?",e.id());
            } else file=Files.readAllBytes(path);
            fault=e.channel();
            if(e.channel().equals("EMAIL")) email(a,e,file);
            else tx.executeWithoutResult(s->{
                jdbc.update("""
                    insert into eam_inbox(org_id,user_id,message_key,category,title,destination,urgent,occurred_at)
                    values(?,?,?,'REPORT',?,'/reports?tab=report-schedules',false,current_timestamp)
                    """,a.orgId(),a.id(),"report-"+e.id(),"报表已生成 · "+p.name());
                sent(e);
            });
            if(e.channel().equals("EMAIL")) sent(e);
        } catch(Exception ex) {
            boolean retry=!fault.equals("ACCESS") && e.attempts()<2;
            jdbc.update("update eam_report_delivery set state=?,attempts=attempts+1,retry_at=?,fault=? where id=?",retry?"RETRY":"FAILED",retry?now.plusMinutes(1L<<e.attempts()).toOffsetDateTime():null,fault+"_FAILED",e.id());
            if(ex instanceof InterruptedException)Thread.currentThread().interrupt();
        }
    }
    void sent(Event e) {jdbc.update("update eam_report_delivery set state='SENT',attempts=attempts+1,retry_at=null where id=?",e.id());}
    @Scheduled(fixedDelayString="${eam.catalog.report-scheduler.poll-delay:PT30S}")
    public void tick() {
        if(!env.getProperty("eam.catalog.report-scheduler.enabled",Boolean.class,true))return;
        var now=ZonedDateTime.now(ZONE).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        jdbc.query("select * from eam_report_design where next_at<=? order by next_at limit 50",rs->{
            var p=parse(rs.getString("spec"),Plan.class); String org=rs.getString("org_id"),id=rs.getString("id"),owner=rs.getString("owner_id");
            var due=rs.getObject("next_at",OffsetDateTime.class);int revision=rs.getInt("revision");
            tx.executeWithoutResult(s->{
                if(jdbc.update("update eam_report_design set next_at=? where id=? and revision=? and next_at=?",next(p,now).toOffsetDateTime(),id,revision,due)==1)
                    enqueue(new CurrentUser(owner,"","","",org),id,p,now);
            });
        },now.toOffsetDateTime());
        for(var e:jdbc.query("select * from eam_report_delivery where retry_at<=? order by retry_at limit 50",this::event,now.toOffsetDateTime())) {
            if(jdbc.update("update eam_report_delivery set state='RUNNING',retry_at=? where id=? and retry_at<=?",OffsetDateTime.now().plusMinutes(10),e.id(),now.toOffsetDateTime())==1)process(e);
        }
    }
}
