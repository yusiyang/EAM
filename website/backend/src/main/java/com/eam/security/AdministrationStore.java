package com.eam.security;

import com.eam.security.Access.CurrentUser;
import com.eam.support.AuditContext;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

@Service
class AdministrationStore {
    final JdbcTemplate db;
    final ObjectMapper json;
    AdministrationStore(JdbcTemplate db, ObjectMapper json) { this.db = db; this.json = json; }

    static String uuid() { return UUID.randomUUID().toString(); }
    static void require(boolean ok, String message) {
        if (!ok) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
    static void conflict(boolean ok) {
        if (!ok) throw new ResponseStatusException(HttpStatus.CONFLICT, "状态已变化，请刷新");
    }
    static CurrentUser admin() { Access.require("ADMIN"); return Access.user(); }
    void lock(String org) {
        db.queryForObject("select org_id from eam_org_scope where org_id=? for update", String.class, org);
    }
    String encode(Object data) {
        try { return json.writeValueAsString(data); }
        catch (JsonProcessingException e) { throw new IllegalStateException(e); }
    }
    record Entry(String id, int revision, Map<String,String> fields, OffsetDateTime updated) {}
    List<Entry> entries(String org, String kind, String id) {
        return db.query("select * from eam_admin_entry where org_id=? and kind=? and (?='' or id=?) order by updated_at desc", (r,n) -> {
            try {
                return new Entry(r.getString("id"), r.getInt("revision"), json.readValue(r.getString("content_json"), new TypeReference<Map<String,String>>(){}), r.getObject("updated_at", OffsetDateTime.class));
            } catch (JsonProcessingException e) { throw new IllegalStateException(e); }
        }, org, kind, id, id);
    }
    Entry get(String org, String kind, String id) {
        require(id != null && !id.isBlank(), "缺少编号");
        return entries(org,kind,id).stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
    String setting(String org, String key, String fallback) {
        return entries(org,"config",key).stream().findFirst().map(e -> e.fields().get("value")).orElse(fallback);
    }
    void put(CurrentUser actor, String kind, String id, int version, Map<String,String> fields) {
        var previous = entries(actor.orgId(),kind,id).stream().findFirst();
        conflict(previous.map(Entry::revision).orElse(0) == version);
        if (version == 0) db.update("insert into eam_admin_entry(org_id,kind,id,revision,content_json,updated_at) values (?,?,?,1,?,current_timestamp)",actor.orgId(),kind,id,encode(fields));
        else conflict(db.update("update eam_admin_entry set content_json=?,revision=revision+1,updated_at=current_timestamp where org_id=? and kind=? and id=? and revision=?",encode(fields),actor.orgId(),kind,id,version)==1);
        audit(actor,"ADMIN_"+kind.toUpperCase(Locale.ROOT),id,previous.map(Entry::fields).orElse(Map.of()),fields);
    }
    void audit(CurrentUser actor, String action, String id, Object before, Object after) {
        HttpServletRequest req = RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a ? a.getRequest() : null;
        String device = req == null ? "" : Objects.toString(req.getHeader("User-Agent"), "");
        db.update("""
            insert into eam_audit(id,org_id,actor_id,action,entity_type,entity_id,occurred_at,details_json,client_ip,page_path)
            values (?,?,?,?,'ADMINISTRATION',?,current_timestamp,?,?,?)
            """,uuid(),actor.orgId(),actor.id(),action,id,encode(Map.of("before",before,"after",after,"device",device.substring(0,Math.min(240,device.length())))),AuditContext.ip(),AuditContext.page());
    }
    List<Map<String,Object>> rows(String sql, Object... args) {
        var rows = db.queryForList(sql,args);
        return rows.stream().map(row -> {
            Map<String,Object> data = new LinkedHashMap<>();
            row.forEach((key,value) -> data.put(key.toLowerCase(Locale.ROOT),value));
            return data;
        }).toList();
    }
    static final String LOGS = """
        select u.username,u.display_name,l.* from (
          select org_id,actor_id,action,entity_type,entity_id,occurred_at,client_ip,page_path,details_json,null as before_json,null as after_json,id as log_id from eam_audit
          union all
          select org_id,actor_id,action,collection,record_id,occurred_at,client_ip,page_path,comment_text,before_json,after_json,cast(id as varchar(36)) from eam_catalog_audit
        ) l left join eam_user u on u.org_id=l.org_id and u.id=l.actor_id where l.org_id=?
        """;
    List<Map<String,Object>> logs(String org, String who, String action, OffsetDateTime start, OffsetDateTime end, int offset) {
        return rows(LOGS+"""
            and (lower(u.username) like ? or u.display_name like ? or l.actor_id=?) and lower(l.action) like ?
            and occurred_at>=? and occurred_at<? order by occurred_at desc,log_id desc limit 101 offset ?
            """,org,"%"+who.toLowerCase(Locale.ROOT)+"%","%"+who+"%",who,"%"+action.toLowerCase(Locale.ROOT)+"%",start,end,offset);
    }
    List<Map<String,Object>> users(String org) {
        return rows("""
            select u.id,u.username,u.display_name,u.role,u.active,u.created_at,max(a.occurred_at) as last_login
            from eam_user u left join eam_audit a on a.org_id=u.org_id and a.actor_id=u.id and a.action='LOGIN'
            where u.org_id=? group by u.id,u.username,u.display_name,u.role,u.active,u.created_at order by u.username
            """,org);
    }
    void notify(String org, String user, String title, boolean urgent, String destination) {
        db.update("""
            insert into eam_inbox(org_id,user_id,message_key,category,title,destination,urgent,occurred_at)
            values (?,?,?,'SYSTEM',?,?,?,current_timestamp)
            """,org,user,"admin:"+uuid(),title,destination,urgent);
    }
}
