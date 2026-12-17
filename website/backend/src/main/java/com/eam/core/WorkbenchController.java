package com.eam.core;

import com.eam.security.Access;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/workbench")
class WorkbenchController {
    private final CoreData data;
    WorkbenchController(CoreData data) { this.data = data; }

    @GetMapping("/preferences/{key}")
    JsonNode preference(@PathVariable String key) {
        var u = Access.user();
        return data.jdbc.query("SELECT settings_json FROM eam_personal_setting WHERE org_id=? AND user_id=? AND setting_key=?",
                (r,i) -> data.node(r.getString(1)), u.orgId(), u.id(), key).stream().findFirst().orElseGet(data.json::createObjectNode);
    }

    @PutMapping("/preferences/{key}")
    @Transactional
    JsonNode save(@PathVariable String key, @RequestBody JsonNode settings) {
        var u = Access.user();
        if (!key.matches("[a-zA-Z0-9_-]{1,48}")) throw CoreData.error(HttpStatus.BAD_REQUEST,"无效偏好名称");
        String value = data.encode(data.attributes(settings));
        data.jdbc.queryForObject("SELECT id FROM eam_user WHERE org_id=? AND id=? FOR UPDATE",String.class,u.orgId(),u.id());
        if (data.jdbc.update("UPDATE eam_personal_setting SET settings_json=? WHERE org_id=? AND user_id=? AND setting_key=?",value,u.orgId(),u.id(),key)==0)
            data.jdbc.update("INSERT INTO eam_personal_setting(org_id,user_id,setting_key,settings_json) VALUES(?,?,?,?)",u.orgId(),u.id(),key,value);
        data.audit(u,"PREFERENCE_SAVED","WORKSPACE",u.id(),Map.of("key",key));
        return settings;
    }

    record Entry(String id,String category,String action,String target,String ip,String page,OffsetDateTime at,
                 JsonNode details,JsonNode before,JsonNode after,boolean urgent,boolean unread) {}

    @GetMapping({"/history","/messages"})
    List<Entry> entries(jakarta.servlet.http.HttpServletRequest request,
            @RequestParam(defaultValue="") String category,@RequestParam(defaultValue="") String keyword,
            @RequestParam(required=false) OffsetDateTime start,@RequestParam(required=false) OffsetDateTime end,
            @RequestParam(required=false) Boolean unread,@RequestParam(defaultValue="0") int offset,
            @RequestParam(defaultValue="51") int limit) {
        var u = Access.user();
        boolean messages = request.getRequestURI().endsWith("/messages");
        var args = new ArrayList<Object>(List.of(u.orgId(),u.id()));
        String sql = messages ? """
            SELECT message_key AS entry_id,category,title AS action,destination AS target,occurred_at,urgent,
                (read_at IS NULL) AS unread FROM eam_inbox WHERE org_id=? AND user_id=?
            """ : """
            SELECT * FROM (
              SELECT a.id AS entry_id,coalesce(d.asset_type,a.entity_type) AS category,a.action,a.entity_id AS target,
                 a.occurred_at,a.client_ip,a.page_path,a.details_json,NULL AS before_json,NULL AS after_json
              FROM eam_audit a LEFT JOIN eam_draft d ON a.entity_type='DRAFT' AND d.org_id=a.org_id AND d.id=a.entity_id
              WHERE a.org_id=? AND a.actor_id=?
              UNION ALL
              SELECT concat('catalog-',id),collection,action,record_id,occurred_at,client_ip,page_path,NULL,before_json,after_json
              FROM eam_catalog_audit WHERE org_id=? AND actor_id=?
            ) events WHERE 1=1
            """;
        if (!messages) args.addAll(List.of(u.orgId(),u.id()));
        if (messages && unread!=null) sql += unread ? " AND read_at IS NULL" : " AND read_at IS NOT NULL";
        if (!category.isBlank()) { sql += " AND category=?"; args.add(category); }
        if (!keyword.isBlank()) { sql += " AND lower(action) LIKE ?"; args.add("%"+keyword.strip().toLowerCase(Locale.ROOT)+"%"); }
        if (start!=null) { sql += " AND occurred_at>=?"; args.add(start); }
        if (end!=null) { sql += " AND occurred_at<?"; args.add(end); }
        sql += " ORDER BY "+(messages?"urgent DESC,":"")+"occurred_at DESC,entry_id DESC LIMIT ? OFFSET ?";
        args.add(Math.max(1,Math.min(500,limit))); args.add(Math.max(0,offset));
        return data.jdbc.query(sql,(r,i)->new Entry(r.getString(1),r.getString(2),r.getString(3),r.getString(4),
                messages?null:r.getString("client_ip"),messages?null:r.getString("page_path"),r.getObject(5,OffsetDateTime.class),
                messages?null:data.node(r.getString("details_json")),messages?null:data.node(r.getString("before_json")),
                messages?null:data.node(r.getString("after_json")),messages&&r.getBoolean("urgent"),messages&&r.getBoolean("unread")),args.toArray());
    }

    @PostMapping("/messages/read")
    @Transactional
    Map<String,Integer> mark(@RequestBody List<String> keys) {
        var u = Access.user();
        if (keys.size()>500) throw CoreData.error(HttpStatus.BAD_REQUEST,"每次最多选择500条消息");
        int count=0;
        for (String key:keys) count+=data.jdbc.update("UPDATE eam_inbox SET read_at=CURRENT_TIMESTAMP WHERE user_id=? AND org_id=? AND message_key=? AND read_at IS NULL",u.id(),u.orgId(),key);
        return Map.of("count",count);
    }

    record Meeting(String title,OffsetDateTime at) {}
    @PostMapping("/meetings")
    @Transactional
    Map<String,String> meeting(@RequestBody Meeting meeting) {
        Access.require("ADMIN","REVIEWER");
        var u=Access.user();
        String title=CoreData.text(meeting.title(),"title",160);
        if (meeting.at()==null || !meeting.at().isAfter(CoreData.now())) throw CoreData.error(HttpStatus.BAD_REQUEST,"请选择未来的会议时间");
        String when=meeting.at().atZoneSameInstant(ZoneId.of("Asia/Shanghai")).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        data.notify(u,"MEETING","评审会议 · "+when+"（北京时间） · "+title,"/workbench?tab=pending","REVIEWER");
        data.audit(u,"MEETING_SENT","MEETING",CoreData.id(),meeting);
        return Map.of("title",title);
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=600000,initialDelay=10000)
    void overdue() {
        var today=LocalDate.now(ZoneId.of("Asia/Shanghai"));
        data.jdbc.query("SELECT org_id,id,name,data_json FROM eam_operation WHERE collection='remediations' AND status<>'CLOSED'",r->{
            String date=data.node(r.getString(4)).path("dueDate").asText("");
            if (date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}") && date.compareTo(today.toString())<0) {
                String key="due:"+r.getString(2)+":"+date;
                data.jdbc.update("""
                    INSERT INTO eam_inbox(org_id,user_id,message_key,category,title,destination,urgent,occurred_at)
                    SELECT u.org_id,u.id,?,'OVERDUE',?,'/governance?tab=remediations',true,CURRENT_TIMESTAMP
                    FROM eam_user u WHERE u.org_id=? AND u.active=true AND NOT EXISTS
                    (SELECT 1 FROM eam_inbox i WHERE i.org_id=u.org_id AND i.user_id=u.id AND i.message_key=?)
                    """,key,"整改逾期 · "+date+" · "+r.getString(3),r.getString(1),key);
            }
        });
    }

    @GetMapping("/alerts")
    List<Map<String,String>> alerts() {
        var u=Access.user();
        var muted=preference("messages").path("muted");
        var args=new ArrayList<Object>(List.of(u.orgId(),u.id()));
        String sql="SELECT message_key,title,destination FROM eam_inbox WHERE org_id=? AND user_id=? AND read_at IS NULL";
        for(var item:muted) { sql+=" AND category<>?"; args.add(item.asText()); }
        return data.jdbc.query(sql+" ORDER BY urgent DESC,occurred_at DESC LIMIT 10",(r,i)->Map.of("id",r.getString(1),"title",r.getString(2),"target",r.getString(3)),args.toArray());
    }
}
