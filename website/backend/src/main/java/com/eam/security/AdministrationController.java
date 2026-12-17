package com.eam.security;

import static com.eam.security.AdministrationStore.*;
import com.eam.security.Access.CurrentUser;
import com.eam.support.AttachmentController;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import org.springframework.http.HttpStatus;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/manage")
class AdministrationController {
    private final AdministrationStore store;
    private final Accounts accounts;
    private final PasswordEncoder encoder;
    private final AttachmentController attachments;
    private final Path directory;
    AdministrationController(AdministrationStore store, Accounts accounts, PasswordEncoder encoder, AttachmentController attachments,
                             @Value("${eam.attachment-dir:./data/attachments}") String directory) {
        this.store=store; this.accounts=accounts; this.encoder=encoder; this.attachments=attachments;
        this.directory=Path.of(directory).toAbsolutePath().normalize();
    }
    static final Map<String,String> FIELDS=Map.of(
        "department","name parent state", "profile","department post contact domain quiet",
        "role","name menus buttons domains scope", "grant","role until", "config","value",
        "dictionary","group name value state", "ticket","name problem cause steps result state",
        "template","name content priority", "file","state");
    static final Set<String> CONFIG=Set.of("risk","reminder","approval","upload","watermark","format","channel","baseline","inventory","idle","retention","expiry");
    @GetMapping("/{tab}")
    Map<String,Object> data(@PathVariable String tab) {
        var actor=admin(); String org=actor.orgId();
        Map<String,Object> out=new LinkedHashMap<>();
        String kinds=switch(tab) {
            case "users","roles" -> "department profile role grant config";
            case "config" -> "config dictionary";
            case "files" -> "file config";
            case "backup" -> "ticket config";
            case "jobs" -> "config";
            case "message" -> "template profile config";
            default -> throw new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND);
        };
        for(String kind:kinds.split(" ")) out.put(kind,store.entries(org,kind,""));
        if(Set.of("users","roles","message").contains(tab)) out.put("users",store.users(org));
        if(tab.equals("message")) out.put("messages",store.rows("""
            select i.message_key,i.title,i.urgent,i.occurred_at,i.read_at,u.username from eam_inbox i
            join eam_user u on i.org_id=u.org_id and i.user_id=u.id where i.org_id=? order by i.occurred_at desc
            """,org));
        if(tab.equals("files")) {
            Path disk=directory;
            while(disk!=null && !Files.exists(disk)) disk=disk.getParent();
            if(disk!=null) { out.put("total",disk.toFile().getTotalSpace()); out.put("free",disk.toFile().getUsableSpace()); }
            out.put("files",store.rows("""
                select a.id,a.file_name,a.size_bytes,a.created_at,a.sha256,a.media_type,u.username from eam_attachment a
                left join eam_user u on u.org_id=a.org_id and u.id=a.owner_id where a.org_id=? order by a.created_at desc
                """,org));
        }
        if(tab.equals("jobs") || tab.equals("backup")) {
            out.put("schedules",store.rows("select task,minutes,enabled,next_run from eam_admin_schedule where org_id=?",org));
            out.put("runs",store.rows("select * from eam_admin_run where org_id=? order by started_at desc limit 500",org));
        }
        return out;
    }
    @GetMapping("/logs")
    List<Map<String,Object>> logs(@RequestParam(defaultValue="") String who,@RequestParam(defaultValue="") String action,
            @RequestParam(defaultValue="1970-01-01T00:00:00Z") OffsetDateTime start,
            @RequestParam(defaultValue="9999-01-01T00:00:00Z") OffsetDateTime end,@RequestParam(defaultValue="0") int offset) {
        var actor=admin(); require(offset>=0 && end.isAfter(start),"时间范围有误");
        return store.logs(actor.orgId(),who,action,start,end,offset);
    }
    record Change(String id,int revision,Map<String,String> fields,List<String> ids,String confirm) {}
    static List<String> selected(Change c) {
        require(c.ids()!=null && !c.ids().isEmpty() && c.ids().size()<=100,"请选择 1 至 100 条记录");
        return c.ids().stream().distinct().toList();
    }
    private Map<String,Object> account(String org,String id) {
        return store.rows("select id,role,active,display_name from eam_user where org_id=? and id=? for update",org,id).stream().findFirst()
            .orElseThrow(()->new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND));
    }
    @PostMapping("/{kind}") @Transactional
    Map<String,Object> change(@PathVariable String kind,@RequestBody Change c) {
        var actor=admin(); String org=actor.orgId();
        require(kind.equals(c.confirm()) && c.fields()!=null,"需要确认操作");
        var f=c.fields(); String id=c.id()==null || c.id().isBlank()?uuid():c.id();
        require(id.length()<=36 && f.size()<=8 && f.values().stream().allMatch(v->v!=null && v.length()<=2000),"字段格式有误");
        store.lock(org);
        if(FIELDS.containsKey(kind)) {
            var keys=Set.of(FIELDS.get(kind).split(" "));
            require(keys.equals(f.keySet()) && !f.getOrDefault("name","-").isBlank(),"字段不完整");
            if(c.revision()==0 && Set.of("department","role","dictionary","ticket","template").contains(kind)) id=uuid();
            switch(kind) {
                case "department" -> {
                    require(Set.of("启用","停用").contains(f.get("state")),"部门状态有误");
                    String parent=f.get("parent"); Set<String> seen=new HashSet<>(Set.of(id));
                    while(!parent.isBlank()) {
                        require(seen.add(parent),"部门层级不能成环");
                        var p=store.get(org,kind,parent).fields(); require("启用".equals(p.get("state")),"上级部门已停用"); parent=p.get("parent");
                    }
                    if("停用".equals(f.get("state"))) {
                        String target=id;
                        require(store.entries(org,kind,"").stream().noneMatch(e->target.equals(e.fields().get("parent")) && "启用".equals(e.fields().get("state"))) &&
                            store.entries(org,"profile","").stream().noneMatch(e->target.equals(e.fields().get("department"))),"请先转移人员及子部门");
                    }
                }
                case "profile" -> {
                    account(org,id);
                    if(!f.get("department").isBlank()) require("启用".equals(store.get(org,"department",f.get("department")).fields().get("state")),"部门停用");
                    require(Set.of("正常","仅紧急").contains(f.get("quiet")),"免打扰设置有误");
                }
                case "role" -> {
                    require(Set.of("本人","本部门","本机构").contains(f.get("scope")),"数据范围有误");
                    require(f.get("buttons").matches("(上传|下载|查看|,)*") && f.get("domains").matches("[A-Z,]*") && f.get("menus").matches("[a-zA-Z0-9_,-]*"),"权限资源有误");
                }
                case "grant" -> {
                    if(!f.get("role").isBlank()) store.get(org,"role",f.get("role"));
                    if(!f.get("until").isBlank()) {
                        try { require(Instant.parse(f.get("until")).isAfter(Instant.now()),"授权已过期"); }
                        catch(DateTimeException ex) { require(false,"授权期限无效"); }
                    }
                    for(String target:selected(c)) {
                        var user=account(org,target); require(!"ADMIN".equals(user.get("role")),"不可限制管理员");
                        int version=store.entries(org,kind,target).stream().findFirst().map(Entry::revision).orElse(0);
                        store.put(actor,kind,target,version,f);
                    }
                    return Map.of("count",selected(c).size());
                }
                case "config" -> {
                    String value=f.get("value"); require(CONFIG.contains(id) && !value.isBlank(),"参数无效");
                    if(Set.of("upload","idle","retention","expiry","approval","baseline","inventory","reminder").contains(id))
                        require(value.matches("[1-9][0-9]{0,4}") && Integer.parseInt(value)<=(id.equals("upload")?5:3650),"参数不在允许范围");
                    if(id.equals("channel")) require("站内消息".equals(value),"当前仅支持站内消息");
                }
                case "ticket" -> {
                    require(!f.get("problem").isBlank(),"请输入故障现象");
                    String old=c.revision()==0?"":store.get(org,kind,id).fields().get("state");
                    String status=f.get("state");
                    require(switch(old) {case "" -> status.equals("待处理"); case "待处理" -> Set.of("待处理","处置中").contains(status); case "处置中" -> status.equals("处置中") || status.equals("已办结") && !f.get("cause").isBlank() && !f.get("steps").isBlank() && !f.get("result").isBlank(); default -> false;},"状态无效或缺少办结信息");
                }
                case "template" -> require(Set.of("紧急","普通").contains(f.get("priority")) && !f.get("content").isBlank(),"模板内容或优先级有误");
                case "file" -> {
                    attachments.get(id); require(Set.of("保留","废弃","临时").contains(f.get("state")),"文件状态无效");
                }
                case "dictionary" -> require(!f.get("group").isBlank() && !f.get("value").isBlank() && Set.of("启用","停用").contains(f.get("state")),"字典无效");
            }
            store.put(actor,kind,id,c.revision(),f);
        } else switch(kind) {
            case "update" -> {
                var old=account(org,id);
                String role=f.getOrDefault("role",""); String active=f.getOrDefault("active","");
                require(Accounts.ROLES.contains(role) && Set.of("true","false","").contains(active),"角色或状态有误");
                require(!actor.id().equals(id) || role.equals("ADMIN") && !active.equals("false"),"不可停用或降级当前管理员");
                accounts.update(actor,id,f.get("displayName"),role,active.isEmpty()?null:Boolean.valueOf(active));
                if(!role.equals(old.get("role")) || active.equals("false")) store.db.update("delete from eam_session where user_id=?",id);
                store.audit(actor,"ACCOUNT_EDIT",id,old,account(org,id));
            }
            case "reset","close","batchRole","freeze","enable" -> {
                for(String target:selected(c)) {
                    var old=account(org,target); require(!target.equals(actor.id()),"不可操作当前账号");
                    if(kind.equals("reset") || kind.equals("close")) {
                        String password=kind.equals("close")?uuid():f.getOrDefault("password","");
                        require(!password.isBlank() && password.length()>=12 && password.getBytes(StandardCharsets.UTF_8).length<=72,"密码至少 12 字符且不超过 72 字节");
                        if(kind.equals("close")) accounts.update(actor,target,null,"VIEWER",false);
                        store.db.update("update eam_user set password_hash=? where org_id=? and id=?",encoder.encode(password),org,target);
                    } else {
                        if(kind.equals("batchRole")) require(Accounts.ROLES.contains(f.getOrDefault("role","")),"角色无效");
                        accounts.update(actor,target,null,kind.equals("batchRole")?f.get("role"):null,kind.equals("batchRole")?null:Boolean.valueOf(kind.equals("enable")));
                    }
                    store.db.update("delete from eam_session where user_id=?",target);
                    store.audit(actor,"ACCOUNT_"+kind.toUpperCase(Locale.ROOT),target,old,account(org,target));
                }
            }
            case "send" -> {
                var template=store.get(org,"template",id); conflict(template.revision()==c.revision());
                var fields=template.fields(); boolean urgent="紧急".equals(fields.get("priority")); int sent=0;
                for(String target:selected(c)) {
                    require(Boolean.TRUE.equals(account(org,target).get("active")),"收件人已停用");
                    if(!urgent && store.entries(org,"profile",target).stream().anyMatch(p->"仅紧急".equals(p.fields().get("quiet")))) continue;
                    store.notify(org,target,fields.get("name")+" · "+fields.get("content"),urgent,"/"); sent++;
                }
                store.audit(actor,"MESSAGE_SEND",id,Map.of(),Map.of("selected",selected(c),"sent",sent)); return Map.of("sent",sent);
            }
            case "export" -> store.audit(actor,"ACCOUNT_EXPORT",actor.id(),Map.of(),Map.of("count",store.users(org).size()));
            default -> require(false,"不支持的操作");
        }
        return Map.of("id",id);
    }
    record ImportBatch(String confirm,List<SessionController.UserRequest> users) {}
    @PostMapping("/import") @Transactional
    Map<String,Integer> bulk(@RequestBody ImportBatch batch) {
        var actor=admin(); require("import".equals(batch.confirm()) && batch.users()!=null && !batch.users().isEmpty() && batch.users().size()<=50,"请导入 1 至 50 个账号");
        for(var row:batch.users()) accounts.create(actor,row.username(),row.displayName(),row.role(),row.password());
        store.audit(actor,"ACCOUNT_IMPORT",actor.id(),Map.of(),Map.of("count",batch.users().size()));
        return Map.of("count",batch.users().size());
    }
}
