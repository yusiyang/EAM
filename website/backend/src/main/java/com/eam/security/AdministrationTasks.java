package com.eam.security;

import static com.eam.security.AdministrationStore.*;
import com.eam.security.Access.CurrentUser;
import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/admin/manage")
class AdministrationTasks {
    private static final Set<String> TASKS=Set.of("idle","archive","cleanup","backup","health","baseline","quality","overdue");
    private final AdministrationStore store;
    private final TransactionTemplate tx;
    private final Path files,archives;
    AdministrationTasks(AdministrationStore store,TransactionTemplate tx,@Value("${eam.attachment-dir:./data/attachments}") String directory) {
        this.store=store; this.tx=tx;
        files=Path.of(directory).toAbsolutePath().normalize(); archives=files.resolveSibling("eam-private-archives");
    }
    record Command(String task,int minutes,boolean enabled,String confirm) {}
    @PostMapping("/schedule")
    Map<String,Boolean> schedule(@RequestBody Command c) {
        var actor=admin(); require("schedule".equals(c.confirm()) && TASKS.contains(c.task()) && c.minutes()>=15 && c.minutes()<=525600,"任务或周期有误");
        tx.executeWithoutResult(s->{
            store.lock(actor.orgId());
            var old=store.rows("select * from eam_admin_schedule where org_id=? and task=?",actor.orgId(),c.task());
            store.db.update("delete from eam_admin_schedule where org_id=? and task=?",actor.orgId(),c.task());
            store.db.update("insert into eam_admin_schedule(org_id,task,enabled,minutes,next_run,owner_id) values(?,?,?,?,?,?)",actor.orgId(),c.task(),c.enabled(),c.minutes(),OffsetDateTime.now().plusMinutes(c.minutes()),actor.id());
            store.audit(actor,"SCHEDULE_EDIT",c.task(),old,c);
        });
        return Map.of("enabled",c.enabled());
    }
    @Scheduled(fixedDelay=60000,initialDelay=60000)
    void poll() {
        for(var row:store.rows("select org_id,task from eam_admin_schedule where enabled=true and next_run<=current_timestamp")) {
            String org=(String)row.get("org_id"),task=(String)row.get("task");
            var actor=tx.execute(s->{
                store.lock(org);
                var due=store.db.query("""
                    select u.* from eam_admin_schedule j join eam_user u on u.org_id=j.org_id and u.id=j.owner_id
                    where j.org_id=? and j.task=? and j.enabled=true and j.next_run<=current_timestamp and u.active=true and u.role='ADMIN'
                    """,(r,n)->new CurrentUser(r.getString("id"),r.getString("username"),r.getString("display_name"),"ADMIN",org),org,task);
                if(due.isEmpty()) return null;
                int minutes=store.db.queryForObject("select minutes from eam_admin_schedule where org_id=? and task=?",Integer.class,org,task);
                store.db.update("update eam_admin_schedule set next_run=? where org_id=? and task=?",OffsetDateTime.now().plusMinutes(minutes),org,task);
                return due.get(0);
            });
            if(actor!=null) execute(actor,task);
        }
    }
    @PostMapping("/run")
    Map<String,String> run(@RequestBody Command c) {
        var actor=admin(); require("run".equals(c.confirm()) && c.task()!=null && TASKS.contains(c.task()),"不支持该任务");
        return execute(actor,c.task());
    }
    private Map<String,String> execute(CurrentUser actor,String task) {
        String org=actor.orgId(),id=uuid();
        tx.executeWithoutResult(status->{
            store.lock(org);
            conflict(store.rows("select id from eam_admin_run where org_id=? and task=? and result='RUNNING' and started_at>?",org,task,OffsetDateTime.now().minusHours(1)).isEmpty());
            store.db.update("insert into eam_admin_run(id,org_id,task,started_at,result,summary) values(?,?,?,current_timestamp,'RUNNING','')",id,org,task);
            store.audit(actor,"TASK_START",id,Map.of(),task);
        });
        String result="SUCCEEDED",summary,artifact=null;
        try {
            switch(task) {
                case "idle" -> {
                    int days=Integer.parseInt(store.setting(org,"idle","90"));
                    var idle=store.rows("""
                        select u.username from eam_user u left join eam_audit a on a.actor_id=u.id and a.org_id=u.org_id and a.action='LOGIN'
                        where u.org_id=? and u.active=true group by u.username,u.created_at having coalesce(max(a.occurred_at),u.created_at)<?
                        """,org,OffsetDateTime.now().minusDays(days));
                    summary=days+" 天无登录记录的启用账号 "+idle.size()+" 个";
                    if(!idle.isEmpty()) store.notify(org,actor.id(),summary,false,"/admin?tab=users");
                }
                case "health" -> {
                    var rows=store.rows("select id,size_bytes from eam_attachment where org_id=?",org); int bad=0;
                    for(var row:rows) {
                        Path path=attachment((String)row.get("id"));
                        if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS) || Files.size(path)!=((Number)row.get("size_bytes")).longValue()) bad++;
                    }
                    summary="检查附件 "+rows.size()+" 个，缺失或大小异常 "+bad+" 个";
                    if(bad>0) store.notify(org,actor.id(),summary,true,"/admin?tab=files");
                }
                case "cleanup" -> {
                    int count=0; var cutoff=OffsetDateTime.now().minusDays(Integer.parseInt(store.setting(org,"expiry","30")));
                    for(var entry:store.entries(org,"file","")) if(entry.updated().isBefore(cutoff) && "临时".equals(entry.fields().get("state"))) {
                        remove(actor,entry.id(),"临时",entry.revision()); count++;
                    }
                    summary="已清理过期临时附件 "+count+" 个";
                }
                case "overdue" -> {
                    int hours=Integer.parseInt(store.setting(org,"approval","48"));
                    int count=store.db.queryForObject("select count(*) from eam_change where org_id=? and status='PENDING_REVIEW' and created_at<?",Integer.class,org,OffsetDateTime.now().minusHours(hours));
                    summary="提交超过 "+hours+" 小时仍待审的变更单 "+count+" 个";
                    if(count>0) store.notify(org,actor.id(),summary,true,"/admin?tab=jobs");
                }
                case "quality" -> {
                    var counts=store.rows("""
                        select count(*) as total,count(case when v.asset_id is not null and trim(v.asset_name)<>''
                        and trim(a.code)<>'' and trim(a.asset_type)<>'' and trim(v.status)<>'' then 1 end) as valid
                        from eam_asset a left join eam_asset_version v on a.org_id=v.org_id and a.id=v.asset_id and a.current_version=v.version_number
                        where a.org_id=?
                        """,org).get(0);
                    long total=((Number)counts.get("total")).longValue(),valid=((Number)counts.get("valid")).longValue();
                    summary=total==0?"当前机构没有资产":String.format(Locale.ROOT,"当前版本、名称、编码、类型和状态完整率 %.2f%%（%d/%d）",valid*100.0/total,valid,total);
                    if(total>valid) store.notify(org,actor.id(),summary,false,"/admin?tab=jobs");
                }
                case "backup","archive","baseline" -> {
                    Files.createDirectories(archives);
                    require(!Files.isSymbolicLink(archives) && !archives.startsWith(files),"存储目录无效");
                    boolean backup=task.equals("backup"); String name=id+(backup?".dump":".json.gz"); Path path=archives.resolve(name);
                    try {
                        if(backup) dump(path); else archive(org,path,task.equals("baseline"));
                        summary="已生成 "+Files.size(path)+" 字节";
                        expire(org,task); artifact=name;
                    } catch(Exception failure) { Files.deleteIfExists(path); throw failure; }
                }
                default -> throw new IllegalArgumentException();
            }
        } catch(Exception failure) {
            if(failure instanceof InterruptedException) Thread.currentThread().interrupt();
            result="FAILED"; summary=failure.getClass().getSimpleName()+" · "+Arrays.toString(Arrays.stream(failure.getStackTrace()).limit(6).toArray());
        }
        store.db.update("update eam_admin_run set finished_at=current_timestamp,result=?,summary=?,artifact=? where org_id=? and id=?",result,summary,artifact,org,id);
        store.audit(actor,"TASK_FINISH",id,task,result);
        if(result.equals("FAILED")) store.notify(org,actor.id(),"运维任务失败 · "+task,true,"/admin?tab=jobs");
        return Map.of("result",result,"summary",summary);
    }
    private Path attachment(String id) {
        require(UUID.fromString(id).toString().equals(id),"文件编号无效"); return files.resolve(id);
    }
    @PostMapping("/clean")
    Map<String,Integer> clean(@RequestBody AdministrationController.Change c) {
        var actor=admin(); require("clean".equals(c.confirm()),"请确认清理"); int count=0;
        for(String id:AdministrationController.selected(c)) { remove(actor,id,"废弃",store.get(actor.orgId(),"file",id).revision()); count++; }
        return Map.of("count",count);
    }
    private void remove(CurrentUser actor,String id,String state,int revision) {
        String org=actor.orgId(); Path path=attachment(id);
        tx.executeWithoutResult(status->{
            store.lock(org); Entry marker=store.get(org,"file",id);
            conflict(marker.revision()==revision && state.equals(marker.fields().get("state")));
            var old=store.rows("select file_name,size_bytes,sha256 from eam_attachment where org_id=? and id=? for update",org,id);
            conflict(old.size()==1 && !Files.isSymbolicLink(path));
            store.audit(actor,"FILE_REMOVE",id,old,state);
            store.db.update("delete from eam_attachment where org_id=? and id=?",org,id);
            store.db.update("delete from eam_admin_entry where org_id=? and kind='file' and id=?",org,id);
            TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization(){
                @Override public void afterCommit() {
                    try { Files.deleteIfExists(path); }
                    catch(IOException e) { store.audit(actor,"FILE_UNLINK_FAILED",id,old,state); throw new UncheckedIOException(e); }
                }
            });
        });
    }
    private void archive(String org,Path file,boolean baseline) throws IOException {
        String sql=baseline?"""
            select b.id as baseline_id,b.sequence_number,b.created_at,m.asset_id,m.version_number,a.code,a.domain,a.asset_type,
                   v.asset_name,v.status,v.attributes_json from eam_org_scope s
            join eam_baseline b on b.org_id=s.org_id and b.id=s.current_baseline_id
            left join eam_baseline_member m on m.org_id=b.org_id and m.baseline_id=b.id
            left join eam_asset a on a.org_id=m.org_id and a.id=m.asset_id
            left join eam_asset_version v on v.org_id=m.org_id and v.asset_id=m.asset_id and v.version_number=m.version_number
            where s.org_id=? order by m.asset_id
            """:LOGS+" order by occurred_at";
        if(baseline) require(!store.rows("select current_baseline_id from eam_org_scope where org_id=? and current_baseline_id is not null",org).isEmpty(),"暂无可归档基线");
        try(var out=new GZIPOutputStream(Files.newOutputStream(file,StandardOpenOption.CREATE_NEW)); var json=store.json.getFactory().createGenerator(out)) {
            json.writeStartArray();
            store.db.query(sql,(org.springframework.jdbc.core.RowCallbackHandler)rs->{
                try {
                    json.writeStartObject();
                    for(int i=1;i<=rs.getMetaData().getColumnCount();i++) json.writeStringField(rs.getMetaData().getColumnLabel(i),rs.getString(i));
                    json.writeEndObject();
                } catch(IOException e) { throw new UncheckedIOException(e); }
            },org);
            json.writeEndArray();
        }
    }
    private void dump(Path file) throws IOException,InterruptedException {
        require(store.db.queryForObject("select count(*) from eam_org_scope",Integer.class)==1,"仅允许单机构整库备份");
        require(store.db.getDataSource()!=null && Boolean.TRUE.equals(store.db.execute((org.springframework.jdbc.core.ConnectionCallback<Boolean>)conn->"PostgreSQL".equals(conn.getMetaData().getDatabaseProductName()))),"需要 PostgreSQL");
        var env=System.getenv();
        var builder=new ProcessBuilder(env.getOrDefault("EAM_PG_DUMP","pg_dump"),"--no-password","--no-owner","--no-privileges","--format=custom",
            "--host",env.getOrDefault("EAM_DB_HOST","127.0.0.1"),"--port",env.getOrDefault("EAM_DB_PORT","5432"),"--username",env.getOrDefault("EAM_DB_USER","eam"),"--dbname",env.getOrDefault("EAM_DB_NAME","eam"));
        builder.environment().put("PGPASSWORD",env.getOrDefault("SPRING_DATASOURCE_PASSWORD",env.getOrDefault("EAM_DB_PASSWORD","")));
        var process=builder.redirectOutput(file.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try { if(!process.waitFor(10,TimeUnit.MINUTES) || process.exitValue()!=0 || Files.size(file)==0) throw new IOException("pg_dump failed"); }
        finally { if(process.isAlive()) process.destroyForcibly(); }
    }
    private void expire(String org,String task) throws IOException {
        var cutoff=OffsetDateTime.now().minusDays(Integer.parseInt(store.setting(org,"retention","30")));
        for(var row:store.rows("select id,artifact from eam_admin_run where org_id=? and task=? and artifact is not null and finished_at<?",org,task,cutoff)) {
            Path path=archives.resolve((String)row.get("artifact")).normalize(); require(archives.equals(path.getParent()),"路径无效");
            Files.deleteIfExists(path); store.db.update("update eam_admin_run set artifact=null where org_id=? and id=?",org,row.get("id"));
        }
    }
    @PostMapping("/download")
    ResponseEntity<FileSystemResource> download(@RequestBody AdministrationController.Change c) {
        var actor=admin(); require("download".equals(c.confirm()),"需要确认下载");
        String name=store.db.queryForList("select artifact from eam_admin_run where org_id=? and id=? and artifact is not null",String.class,actor.orgId(),c.id()).stream().findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));
        Path path=archives.resolve(name).normalize(); require(archives.equals(path.getParent()) && !Files.isSymbolicLink(archives) && Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS),"文件不可用");
        store.audit(actor,"ARTIFACT_DOWNLOAD",c.id(),Map.of(),name);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=\""+name+"\"").contentType(MediaType.APPLICATION_OCTET_STREAM).body(new FileSystemResource(path));
    }
}
