package com.eam.core;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import java.time.LocalDateTime;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:simulation;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa","spring.datasource.password=","eam.demo.enabled=true","eam.demo.password=local-test-password",
        "eam.bootstrap.username=admin","eam.bootstrap.password=local-test-password","eam.bootstrap.org-id=simulation-test"})
@AutoConfigureMockMvc
class SimulationFlowTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    String author,reviewer;
    JsonNode send(String token,String path,Object body,int expected) throws Exception {
        var req=post("/api/v1"+path).contentType("application/json").content(json.writeValueAsBytes(body));
        if(token!=null) req.header("Authorization",token);
        var response=mvc.perform(req).andReturn().getResponse();
        assertEquals(expected,response.getStatus(),response.getContentAsString());
        return json.readTree(response.getContentAsByteArray());
    }
    String login(String name) throws Exception {
        return "Bearer "+send(null,"/session/login",Map.of("username",name,"password","local-test-password"),200).path("token").asText();
    }
    String change(Map<String,Object> body) throws Exception {
        var draft=send(author,"/modeling/drafts",body,201);
        return send(author,"/governance/changes",Map.of("draftId",draft.path("id"),"draftRevision",1,"reason","仿真测试"),201).path("id").asText();
    }
    String release(String change) throws Exception {
        return send(reviewer,"/governance/changes/"+change+"/decisions",Map.of("decision","APPROVE"),200).path("assetId").asText();
    }
    @Test void multiSourceCycle() {
        var nodes=List.of("a","b","c","d","e").stream().map(id -> new CoreData.Asset(id,id,id,"APPLICATION","SYSTEM",
                "ACTIVE",1,"org",json.createObjectNode(),CoreData.now())).toList();
        var graph=new CoreData.Graph(nodes,List.of(new CoreData.Edge("1","a","b","READ"),
                new CoreData.Edge("2","b","c","CALL"),new CoreData.Edge("3","c","a","SYNC"),
                new CoreData.Edge("4","b","d","WRITE"),new CoreData.Edge("5","e","c","CALL")));
        var result=Simulation.traverse(graph,List.of("a","e"),0);
        assertEquals(3,result.totalCount());
        assertEquals(2,result.directCount());
        assertEquals(2,result.impactedAssets().get(2).depth());
        assertEquals("INBOUND",result.impactedAssets().get(1).path().get(0).direction());
        assertEquals(2,Simulation.traverse(graph,List.of("a","e"),1).totalCount());
    }

    @Test void riskBoundaries() {
        assertEquals(List.of("LOW","MEDIUM","MEDIUM","HIGH","HIGH","CRITICAL"),
                List.of(24,25,49,50,74,75).stream().map(SimulationAssessment::level).toList());
        var start=LocalDateTime.parse("2027-01-01T01:00");
        var plan=new SimulationAssessment.Plan("测试",List.of(),start,start.plusHours(1),0,"中",null,1,"低");
        assertTrue(SimulationAssessment.peak(plan,"22:00-02:00"));
        assertFalse(SimulationAssessment.peak(plan,"02:00-03:00"));
        assertNull(SimulationAssessment.peak(plan,"未提供"));
    }

    @Test void workflow() throws Exception {
        author=login("designer"); reviewer=login("reviewer");
        var a=release(change(Map.of("code","SIM-A","name","A","domain","APPLICATION","type","SYSTEM","attributes",Map.of("importance","HIGH","peakHours","22:00-02:00","sensitivity","HIGH"))));
        var b=release(change(Map.of("code","SIM-B","name","B","domain","APPLICATION","type","SYSTEM","attributes",Map.of("tier",1))));
        var old=send(author,"/simulation/runs",Map.of("assetId",a),201);
        assertTrue(old.path("result").path("assessment").isNull() || old.path("result").path("assessment").isMissingNode());
        var targets=List.of(Map.of("assetId",a,"type","应用版本升级","detail","v2"),Map.of("assetId",b,"type","数据库迁移","detail","迁移"));
        var plan=Map.of("targets",targets,"requirement","升级","start","2027-01-01T01:00","end","2027-01-01T03:00","downtime",70,"priority","高","effort",2,"pressure","低");
        var alt=new HashMap<String,Object>(plan); alt.put("downtime",0);
        var batch=List.of(Map.of("assetId",a,"scenario","A","plan",plan),Map.of("assetId",a,"scenario","B","plan",alt));
        send(login("viewer"),"/simulation/batch",batch,403);
        var invalid=new HashMap<String,Object>(plan);
        invalid.put("targets",List.of(targets.get(0),targets.get(0)));
        send(author,"/simulation/batch",List.of(batch.get(0),Map.of("assetId",a,"plan",invalid)),400);
        assertEquals(1,db.queryForObject("select count(*) from eam_simulation_run",Integer.class));
        var runs=send(reviewer,"/simulation/batch",batch,200);
        assertEquals("CRITICAL",runs.get(0).path("riskLevel").asText());
        assertEquals(0,runs.get(0).path("affectedCount").asInt());
        String id=runs.get(0).path("id").asText(), path="/simulation/runs/"+id;
        var notes=Map.of("notes","说明","emergencyPlan","回切","revision",0);
        assertEquals("说明",send(author,path+"/report",notes,200).path("notes").asText());
        send(author,path+"/report",notes,409);
        var owner=db.queryForObject("select id from eam_user where username='designer'",String.class);
        var task=Map.of("assetId",a,"owner",owner,"due",LocalDate.now().plusDays(1),"action","回滚验证");
        send(reviewer,path+"/assignments",task,403);
        assertEquals(send(author,path+"/assignments",task,200),send(author,path+"/assignments",task,200));
        assertEquals(1,db.queryForObject("select count(*) from eam_operation where collection='remediations'",Integer.class));
        var ticket=change(Map.of("assetId",a,"name","升级 A"));
        send(author,path+"/select",Map.of("runs",List.of(id,runs.get(1).path("id")),"changeId",ticket,"reason","满足窗口"),200);
        var proof=Map.of("evidence","验收记录");
        send(author,path+"/archive",proof,409);
        release(ticket);
        var archived=send(author,path+"/archive",proof,200);
        assertEquals("COMPLETED",db.queryForObject("select status from eam_operation where id=?",String.class,archived.path("caseId").asText()));
        var solo=send(author,"/simulation/runs",Map.of("assetId",a,"maxDepth",0,"plan",plan),201);
        var soloTicket=change(Map.of("assetId",b,"name","升级 B"));
        release(soloTicket);
        var result=send(author,"/simulation/runs/"+solo.path("id").asText()+"/archive",Map.of("changeId",soloTicket,"evidence","已验收"),200);
        assertFalse(result.path("caseId").asText().isBlank());
    }
}
