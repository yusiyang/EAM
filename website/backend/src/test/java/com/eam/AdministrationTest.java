package com.eam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.*;

@SpringBootTest(classes=EamApplication.class,properties={"spring.datasource.url=jdbc:h2:mem:administration;MODE=PostgreSQL;DB_CLOSE_DELAY=-1","spring.datasource.username=sa","spring.datasource.password=","eam.demo.enabled=true","eam.demo.password=local-test-password","eam.bootstrap.username=admin","eam.bootstrap.password=local-test-password","eam.bootstrap.org-id=admin-test","eam.attachment-dir=target/administration-test/files"})
@AutoConfigureMockMvc
class AdministrationTest {
    static final String ROOT="/api/v1/admin/manage/";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    String token;
    @BeforeEach void authenticate() throws Exception { token=login("admin"); }
    String login(String name) throws Exception {
        return "Bearer "+response(mvc.perform(post("/api/v1/session/login").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(Map.of("username",name,"password","local-test-password"))))).get("token").asText();
    }
    JsonNode response(ResultActions request) throws Exception {
        return json.readTree(request.andExpect(status().is2xxSuccessful()).andReturn().getResponse().getContentAsByteArray());
    }
    ResultActions submit(String path,Object data) throws Exception {
        return mvc.perform(post(ROOT+path).header("Authorization",token).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(data)));
    }
    ResultActions change(String kind,String id,int revision,Object fields,String...ids) throws Exception {
        return submit(kind,Map.of("confirm",kind,"id",id,"revision",revision,"fields",fields,"ids",ids));
    }
    @Test void accessAndAudit() throws Exception {
        mvc.perform(get(ROOT+"users")).andExpect(status().isUnauthorized());
        mvc.perform(get(ROOT+"roles").header("Authorization",login("viewer"))).andExpect(status().isForbidden());
        for(String tab:List.of("users","roles","config","jobs","files","backup","message")) response(mvc.perform(get(ROOT+tab).header("Authorization",token)));
        var logs=response(mvc.perform(get(ROOT+"logs?action=LOGIN").header("Authorization",token)));
        assertThat(logs.size()).isPositive(); assertThat(logs.toString()).doesNotContain("local-test-password",token);
        submit("config",Map.of("id","upload","fields",Map.of("value","3"))).andExpect(status().isBadRequest());
        change("config","upload",0,Map.of("value","6")).andExpect(status().isBadRequest());
    }
    @Test void hierarchyAndIsolation() throws Exception {
        var fields=Map.of("name","综合部","parent","","state","启用");
        String id=response(change("department","",0,fields)).get("id").asText();
        change("department",id,1,Map.of("name","综合部","parent",id,"state","启用")).andExpect(status().isBadRequest());
        change("department",id,2,fields).andExpect(status().isConflict());
        db.update("insert into eam_org_scope(org_id) values('admin-foreign')");
        db.update("insert into eam_admin_entry values ('admin-foreign','department','foreign',1,'{}',current_timestamp)");
        change("department",id,1,Map.of("name","综合部","parent","foreign","state","启用")).andExpect(status().isNotFound());
    }
    @Test void jobsAndTickets() throws Exception {
        submit("run",Map.of("confirm","run","task","shell")).andExpect(status().isBadRequest());
        for(String task:List.of("idle","health","archive","overdue","quality","cleanup")) {
            submit("schedule",Map.of("confirm","schedule","task",task,"minutes",60,"enabled",false)).andExpect(status().isOk());
            submit("run",Map.of("confirm","run","task",task)).andExpect(jsonPath("$.result").value("SUCCEEDED"));
        }
        var ticket=new HashMap<>(Map.of("name","登录","problem","异常","cause","","steps","","result","","state","待处理"));
        String id=response(change("ticket","",0,ticket)).get("id").asText();
        ticket.put("state","已办结"); change("ticket",id,1,ticket).andExpect(status().isBadRequest());
        ticket.put("state","处置中"); change("ticket",id,1,ticket).andExpect(status().isOk());
        ticket.putAll(Map.of("state","已办结","steps","核查","cause","超时","result","恢复")); change("ticket",id,2,ticket).andExpect(status().isOk());
    }
    @Test void failureAlertsAndPrivateDownloads() throws Exception {
        submit("run",Map.of("confirm","run","task","baseline")).andExpect(jsonPath("$.result").value("FAILED"));
        assertThat(db.queryForObject("select count(*) from eam_inbox where urgent=true and title like '%baseline%'",Integer.class)).isPositive();
        submit("run",Map.of("confirm","run","task","archive")).andExpect(jsonPath("$.result").value("SUCCEEDED"));
        String id=db.queryForObject("select id from eam_admin_run where task='archive' order by started_at desc limit 1",String.class);
        submit("download",Map.of("id",id,"confirm","download")).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"));
        submit("download",Map.of("id","../outside","confirm","download")).andExpect(status().isNotFound());
    }
    @Test void resetRevokesSessionAndDoesNotLogPassword() throws Exception {
        var row=Map.of("username","fresh","displayName","用户","role","VIEWER","password","local-test-password");
        submit("import",Map.of("confirm","import","users",List.of(row))).andExpect(status().isOk());
        String session=login("fresh"); String id=db.queryForObject("select id from eam_user where username='fresh'",String.class);
        change("reset","",0,Map.of("password","too short"),id).andExpect(status().isBadRequest());
        change("reset","",0,Map.of("password","rotated-test-password"),id).andExpect(status().isOk());
        mvc.perform(get("/api/v1/session/me").header("Authorization",session)).andExpect(status().isUnauthorized());
        assertThat(db.queryForObject("select count(*) from eam_audit where details_json like '%rotated-test-password%'",Integer.class)).isZero();
        change("update",id,0,Map.of("role","REVIEWER","displayName","调岗","active","true")).andExpect(status().isOk());
        change("close","",0,Map.of(),id).andExpect(status().isOk());
        assertThat(db.queryForObject("select active from eam_user where id=?",Boolean.class,id)).isFalse();
    }
    @Test void grantsLimitFilesAndCleanupRequiresDiscard() throws Exception {
        String target=db.queryForObject("select id from eam_user where username='designer'",String.class);
        String session=login("designer");
        var role=Map.of("name","仅查看","menus","files","buttons","查看","domains","BUSINESS","scope","本人");
        String roleId=response(change("role","",0,role)).get("id").asText();
        change("grant","",0,Map.of("role",roleId,"until",""),target).andExpect(status().isOk());
        mvc.perform(multipart("/api/v1/attachments").file("file","text".getBytes()).header("Authorization",session)).andExpect(status().isForbidden());
        var upload=new org.springframework.mock.web.MockMultipartFile("file","check.txt","text/plain","ok".getBytes());
        String id=response(mvc.perform(multipart("/api/v1/attachments").file(upload).header("Authorization",token))).get("id").asText();
        change("clean","",0,Map.of(),id).andExpect(status().isNotFound());
        change("file",id,0,Map.of("state","废弃")).andExpect(status().isOk());
        change("clean","",0,Map.of(),id).andExpect(status().isOk());
        mvc.perform(get("/api/v1/attachments/"+id).header("Authorization",token)).andExpect(status().isNotFound());
    }
    @Test void inboxRespectsQuietMode() throws Exception {
        String target=db.queryForObject("select id from eam_user where username='viewer'",String.class);
        change("profile",target,0,Map.of("department","","post","","domain","","contact","","quiet","仅紧急")).andExpect(status().isOk());
        for(String priority:List.of("普通","紧急")) {
            String id=response(change("template","",0,Map.of("name","盘点","content","请核对","priority",priority))).get("id").asText();
            change("send",id,1,Map.of(),target).andExpect(jsonPath("$.sent").value(priority.equals("普通")?0:1));
        }
        String key=db.queryForObject("select message_key from eam_inbox where user_id=? and title like '盘点%'",String.class,target);
        mvc.perform(post("/api/v1/workbench/messages/read").header("Authorization",login("viewer")).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(List.of(key)))).andExpect(status().isOk());
        assertThat(db.queryForObject("select count(*) from eam_inbox where user_id=? and message_key=? and read_at is not null",Integer.class,target,key)).isOne();
    }
}
