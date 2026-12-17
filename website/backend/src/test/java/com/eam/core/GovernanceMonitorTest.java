package com.eam.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.eam.EamApplication;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes=EamApplication.class, properties={
    "spring.datasource.url=jdbc:h2:mem:governance-monitor;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa","spring.datasource.password=","eam.demo.enabled=true",
    "eam.demo.password=local-test-password","eam.bootstrap.username=admin","eam.bootstrap.password=local-test-password",
    "eam.bootstrap.org-id=monitor-test","eam.governance.cron=-","eam.catalog.report-scheduler.enabled=false"})
@AutoConfigureMockMvc
class GovernanceMonitorTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired GovernanceMonitor monitor;

    JsonNode call(String token,String path,Object body,int expected) throws Exception {
        var request=body==null ? get("/api/v1"+path) : post("/api/v1"+path).contentType("application/json").content(json.writeValueAsBytes(body));
        var result=mvc.perform(request.header("Authorization",token)).andExpect(status().is(expected)).andReturn();
        return json.readTree(result.getResponse().getContentAsByteArray());
    }
    String login(String user) throws Exception {
        return "Bearer "+call("","/session/login",Map.of("username",user,"password","local-test-password"),200).get("token").asText();
    }
    @Test void routeScanVerifyAndRestore() throws Exception {
        jdbc.update("""
            INSERT INTO eam_user(id,org_id,username,display_name,role,password_hash,active,created_at)
            SELECT 'second',org_id,'second','Second',role,password_hash,true,created_at FROM eam_user WHERE username='reviewer'
            """);
        String author=login("designer"),first=login("reviewer"),second=login("second");
        var draft=call(author,"/modeling/drafts",Map.of("domain","APPLICATION","type","SYSTEM","code","MON","name","Monitor","attributes",Map.of("owner","designer")),201);
        var request=Map.of("draftId",draft.get("id"),"draftRevision",1,"reason","test");
        String reviewer=jdbc.queryForObject("SELECT id FROM eam_user WHERE username='reviewer'",String.class);
        String applications="/governance/desk/applications";
        call(author,applications,Map.of("request",request,"reviewers",List.of(reviewer)),422);
        call(author,applications,Map.of("request",request,"reviewers",List.of(reviewer,reviewer)),422);
        var change=call(author,applications,Map.of("request",request,"reviewers",List.of(reviewer,"second"),
                "file",Map.of("name","review.pdf","content","JVBERi0xLjQK")),200);
        String route="/governance/desk/changes/"+change.get("id").asText()+"/1";
        assertThat(call(first,route,null,200).get("files").size()).isOne();
        String asset=change.get("assetId").asText();
        String path="/governance/changes/"+change.get("id").asText()+"/decisions";
        var yes=Map.of("decision","APPROVE","comment","checked","round",1);
        call(second,path,yes,403);
        assertThat(call(first,path,yes,200).get("status").asText()).isEqualTo("PENDING_REVIEW");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM eam_asset WHERE id=?",Integer.class,asset)).isZero();
        call(first,path,yes,403);
        var returned=call(second,path,Map.of("decision","RETURN","round",1,"comment","revise"),200);
        assertThat(returned.get("status").asText()).isEqualTo("RETURNED");
        call(author,"/governance/changes/"+change.get("id").asText()+"/retry",Map.of(),200);
        var again=Map.of("decision","APPROVE","comment","checked again","round",2);
        call(second,path,again,403);
        call(first,path,yes,409);
        call(first,path,again,200);
        assertThat(call(second,path,again,200).get("status").asText()).isEqualTo("RELEASED");
        String op=UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO eam_operation(id,org_id,collection,code,name,status,description,data_json,revision,updated_at)
            SELECT ?,org_id,'retirements','RET','Retire','DRAFT','','{}',1,? FROM eam_user WHERE username='designer'
            """,op,CoreData.now());
        String files="/governance/desk/retirements/"+op;
        var file=Map.of("name","proof.pdf","content","JVBERi0xLjQK");
        call(first,files+"/1",file,403);
        call(author,files+"/1",file,200);
        assertThat(call(first,files,null,200).size()).isOne();
        jdbc.update("UPDATE eam_asset_version SET attributes_json=?,created_at=? WHERE asset_id=?","{\"owner\":\"designer\",\"parentCode\":\"MISSING\"}",CoreData.now().minusDays(100),asset);
        monitor.scheduled();
        call(first,"/governance/monitor/runs",Map.of(),200);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM eam_monitor_task WHERE asset_id=?",Integer.class,asset)).isEqualTo(2);
        String task=jdbc.queryForObject("SELECT id FROM eam_monitor_task WHERE asset_id=? AND kind='RULE'",String.class,asset);
        String tasks="/governance/monitor/tasks/"+task;
        call(author,tasks,Map.of("action","START","note","started"),200);
        call(author,tasks,Map.of("action","SUBMIT","note","check"),200);
        call(first,tasks,Map.of("action","CLOSE","note","review"),422);
        call(author,"/governance/desk/restore",Map.of("assetId",asset,"version",1,"reason","current"),409);
        var edit=call(author,"/modeling/drafts",Map.of("assetId",asset,"attributes",Map.of("owner","designer")),201);
        var next=call(author,"/governance/changes",Map.of("draftId",edit.get("id"),"draftRevision",1,"reason","repair"),201);
        String repair="/governance/changes/"+next.get("id").asText()+"/decisions";
        call(first,repair,yes,200);
        var released=call(second,repair,yes,200);
        call(first,tasks,Map.of("action","CLOSE","note","review"),200);
        var restore=call(author,"/governance/desk/restore",Map.of("assetId",asset,"version",1,"reason","inspect"),200);
        assertThat(restore.get("status").asText()).isEqualTo("DRAFT");
        assertThat(jdbc.queryForObject("SELECT current_version FROM eam_asset WHERE id=?",Integer.class,asset)).isEqualTo(2);
        assertThat(call(first,"/governance/desk/assets/"+asset+"/history",null,200).size()).isEqualTo(2);
        call(first,"/governance/desk/compare",Map.of("from",released.get("baseBaselineId"),"to",released.get("baselineId")),200);
        assertThat(call(first,"/governance/desk/audit",null,200).findValuesAsText("action")).contains("VERSION_COMPARE","ROLLBACK_REQUESTED","CHANGE_STEP_APPROVED");
    }
}
