package com.eam.core;

import com.eam.catalog.ReportRemediation;
import com.eam.security.Access;
import java.time.*;
import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static com.eam.core.ReportSheets.ZONE;

@RestController
@RequestMapping("/api/v1/reporting/studio/health-watch")
class ReportHealthWatch {
    private final CoreData data;
    private final ReportSheets sheets;
    private final ReportRemediation remediation;
    private final Environment env;
    ReportHealthWatch(CoreData data,ReportSheets sheets,ReportRemediation remediation,Environment env) {
        this.data=data;this.sheets=sheets;this.remediation=remediation;this.env=env;
    }
    record Status(boolean enabled,String result) {}
    @GetMapping
    Status status() {
        Access.require("ADMIN");
        return data.jdbc.query("select last_result from eam_report_health_watch where org_id=?",(rs,i)->new Status(true,rs.getString(1)),Access.user().orgId()).stream().findFirst().orElse(new Status(false,""));
    }
    @PostMapping @Transactional
    public Status toggle(@RequestBody Status input) {
        Access.require("ADMIN");var actor=Access.user();data.baseline(actor.orgId(),true);
        data.jdbc.update("delete from eam_report_health_watch where org_id=?",actor.orgId());
        if(input.enabled())data.jdbc.update("insert into eam_report_health_watch(org_id,owner_id,next_at) values(?,?,current_timestamp)",actor.orgId(),actor.id());
        data.audit(actor,"REPORT_HEALTH_WATCH","REPORT","health",Map.of("enabled",input.enabled()));return status();
    }
    @Scheduled(fixedDelayString="PT1M")
    public void scan() {
        if(!env.getProperty("eam.catalog.report-scheduler.enabled",Boolean.class,true))return;
        var actors=data.jdbc.query("""
            select u.* from eam_report_health_watch w join eam_user u on u.org_id=w.org_id and u.id=w.owner_id
            where u.active=true and u.role='ADMIN' and w.next_at<=current_timestamp
            """,(rs,i)->new Access.CurrentUser(rs.getString("id"),rs.getString("username"),rs.getString("display_name"),rs.getString("role"),rs.getString("org_id")));
        for(var actor:actors) {
            if(data.jdbc.update("update eam_report_health_watch set next_at=? where org_id=? and owner_id=? and next_at<=current_timestamp",OffsetDateTime.now().plusDays(1),actor.orgId(),actor.id())!=1)continue;
            var previous=SecurityContextHolder.getContext();String result;
            try {
                // Run the existing catalog workflow under the active administrator who opted in.
                var context=SecurityContextHolder.createEmptyContext();
                context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(actor,null,List.of()));
                SecurityContextHolder.setContext(context);
                int count=0,errors=0;
                for(var row:sheets.read(actor,new ReportSheets.Filter("health",null,null,"","")).rows()) {
                    if(!row.get(3).equals("高危"))continue;
                    try {if(remediation.assign(row.get(10),row.get(0),row.get(2),LocalDate.now(ZONE).plusDays(7)))count++;}
                    catch(RuntimeException failure){errors++;}
                }
                result="新增 "+count+" 项，失败 "+errors+" 项";
            } catch(RuntimeException failure) {result="扫描失败";}
            finally {SecurityContextHolder.setContext(previous);}
            data.jdbc.update("update eam_report_health_watch set last_result=? where org_id=? and owner_id=?",LocalDate.now(ZONE)+" · "+result,actor.orgId(),actor.id());
        }
    }
}
