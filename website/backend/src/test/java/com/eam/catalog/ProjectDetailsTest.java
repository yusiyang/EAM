package com.eam.catalog;

import static org.assertj.core.api.Assertions.*;
import com.eam.security.Access.CurrentUser;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:projectdetails;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.password=", "eam.demo.enabled=false",
        "eam.bootstrap.enabled=false", "eam.catalog.report-scheduler.enabled=false"})
class ProjectDetailsTest {
    @Autowired ProjectDetailsController details;
    @Autowired JdbcTemplate db;
    @Autowired CatalogService catalog;
    @Autowired ObjectMapper mapper;
    String org = UUID.randomUUID().toString();

    void login(String role) {
        String id = UUID.randomUUID().toString();
        db.update("INSERT INTO eam_user(id,org_id,username,display_name,role,password_hash,created_at) VALUES(?,?,?,?,?,?,CURRENT_TIMESTAMP)",
                id, org, id, role, role, "disabled");
        var principal = new CurrentUser(id, id, role, role, org);
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, java.util.List.of()));
    }

    @BeforeEach void setup() {
        db.update("INSERT INTO eam_org_scope(org_id) VALUES(?)", org);
        login("DESIGNER");
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    ObjectNode body() throws Exception {
        return (ObjectNode) mapper.readTree("""
                {"project":{"code":"TEST","name":"测试","data":{"businessDomain":"A"}},
                 "profile":{"type":"新建","allowance":0,"plan":[{"name":"应用一","kind":"应用","domain":"B"}],
                 "rules":[{"index":0,"category":"网络安全","basis":"测试标准","severity":"HIGH","attribute":"tls","expected":"true"}]}}
                """);
    }

    @Test void atomicSaveAndIsolation() throws Exception {
        var invalid = body();
        ((ObjectNode) invalid.get("profile")).put("budget", "-1");
        assertThatThrownBy(() -> details.save(invalid)).isInstanceOf(ResponseStatusException.class);
        var item = details.save(body());
        assertThat(details.ledger().entries()).hasSize(1);
        assertThat(details.checks(item.id()).path("warnings")).hasSize(1);
        assertThat(details.checks(item.id()).path("blocked").asBoolean()).isTrue();
        login("VIEWER");
        assertThatThrownBy(() -> details.save(body())).isInstanceOf(ResponseStatusException.class);
        org = UUID.randomUUID().toString();
        setup();
        assertThat(details.ledger().entries()).isEmpty();
        assertThatThrownBy(() -> details.checks(item.id())).isInstanceOf(ResponseStatusException.class);
    }

    private ObjectNode action(String name) {
        return mapper.createObjectNode().put("action", name).put("comment", "测试意见");
    }

    @Test void approvedGateAndUnresolvedChecksBecomeBlockingRisks() throws Exception {
        var project = details.save(body());
        var gates = CatalogDefinitions.get("project-gates");
        var payload = mapper.createObjectNode().put("code", "PRE").put("name", "预审");
        payload.putObject("data").put("projectId", project.id()).put("gateType", "PRE_REVIEW")
                .put("expiresAt", java.time.Instant.now().plusSeconds(600).toString()).put("planVersionId", "v1")
                .putArray("attachmentVersionIds").add("file-v1");
        var gate = catalog.create(gates, payload);
        catalog.action(gates, gate.id(), action("submit"), null);
        details.action(project.id(), action("submit_pre_review"));
        login("REVIEWER");
        catalog.action(gates, gate.id(), action("approve").put("evidence", "approval-1"), null);
        var approve = action("approve_pre_review").put("evidence", gate.id());
        approve.putObject("assessment").put("duplicate", "否").put("roadmap", "是").put("basis", "测试评审");
        details.action(project.id(), approve);
        login("DESIGNER");
        details.action(project.id(), action("start_implementation"));
        details.action(project.id(), action("submit_go_live"));
        var result = details.checks(project.id());
        assertThat(result.path("risks")).hasSize(1);
        assertThat(result.at("/risks/0/data/severity").asText()).isEqualTo("HIGH");
        assertThat(details.ledger().events()).anyMatch(e -> e.collection().equals("risks"));
        login("REVIEWER");
        catalog.action(CatalogDefinitions.get("risks"), result.at("/risks/0/id").asText(), action("close").put("evidence", "verification"), null);
        assertThat(details.checks(project.id()).path("blocked").asBoolean()).isTrue();
    }

    @Test void reviewHistoryAndStaleRevision() throws Exception {
        var item = details.save(body());
        var submit = mapper.createObjectNode().put("action", "submit_pre_review").put("revision", item.revision()).put("comment", "");
        var pending = details.action(item.id(), submit);
        assertThatThrownBy(() -> details.action(item.id(), submit)).isInstanceOf(ResponseStatusException.class);
        login("REVIEWER");
        details.action(item.id(), mapper.createObjectNode().put("action", "return_pre_review")
                .put("revision", pending.revision()).put("comment", "补充方案"));
        assertThat(details.ledger().entries()).extracting(ProjectDetailsController.Entry::kind).containsExactly("REPORT", "REPORT", "PROFILE");
        assertThat(details.ledger().decisions().get(0).comment()).isEqualTo("补充方案");
    }
}
