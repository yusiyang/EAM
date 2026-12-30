package com.eam.core;

import static org.junit.jupiter.api.Assertions.*;
import com.eam.security.Access.CurrentUser;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

class ModelWorkspaceTest {
    private CoreData data;
    private RelationTypes relationTypes;
    private ModelWorkspaceController workspace;
    private String draft;

    private void login(String id,String org,String role) {
        var user=new CurrentUser(id,id,id,role,org);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user,null,List.of()));
    }

    @BeforeEach void setup() {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:"+CoreData.id()+";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__eam_core.sql"),
                new ClassPathResource("db/migration/V2__operations.sql"),
                new ClassPathResource("db/migration/V4__consulting_model_import.sql"),
                new ClassPathResource("db/migration/V8__workbench.sql"),
                new ClassPathResource("db/migration/V13__model_snapshots.sql")).execute(ds);
        data=new CoreData(new JdbcTemplate(ds),new ObjectMapper().findAndRegisterModules());
        relationTypes=new RelationTypes(data.jdbc,data.json);
        data.jdbc.update("INSERT INTO eam_org_scope(org_id) VALUES ('A'),('B')");
        data.jdbc.update("INSERT INTO eam_user VALUES('owner','A','owner','owner','DESIGNER','unused',true,CURRENT_TIMESTAMP)");
        login("owner","A","DESIGNER");
        workspace=new ModelWorkspaceController(data,new Modeling(data,relationTypes),"A");
        draft=workspace.start(new ModelWorkspaceController.Initial(new Modeling.NewDraft(null,"BUSINESS","DOMAIN","D","原名",data.node("{}"),null),List.of(),null)).id();
    }
    @AfterEach void close(){ SecurityContextHolder.clearContext(); if(data!=null)data.jdbc.execute("SHUTDOWN"); }
    @Test void selectionRequiresLocalRatedTechnologyAndRecordsAudit(){
        var selection=new ModelWorkspaceController.Selection("支付","L2");
        data.jdbc.update("INSERT INTO eam_asset VALUES('tech','A','TECHNOLOGY','DATABASE','DB',1)");
        data.jdbc.update("INSERT INTO eam_asset_version VALUES('A','tech',1,'DB','ACTIVE','{}',CURRENT_TIMESTAMP)");
        assertThrows(ResponseStatusException.class,()->workspace.select("tech",selection));
        data.jdbc.update("UPDATE eam_asset_version SET attributes_json=?", "{\"complianceLevel\":\"合规\",\"prohibited\":true}");
        assertThrows(ResponseStatusException.class,()->workspace.select("tech",selection));
        data.jdbc.update("UPDATE eam_asset_version SET attributes_json=?", "{\"complianceLevel\":\"合规\",\"scenario\":\"支付\",\"systemLevel\":\"L2\"}");
        workspace.select("tech",selection);
        assertEquals(1,data.jdbc.queryForObject("SELECT COUNT(*) FROM eam_audit WHERE action='MODEL_TECH_SELECTED'",Integer.class));
        login("owner","B","ADMIN");
        assertThrows(ResponseStatusException.class,()->workspace.select("tech",selection));
        assertThrows(ResponseStatusException.class,workspace::totals);
    }

    @Test void lockedDraftCannotBeRestored(){
        var request=new ModelWorkspaceController.Capture(1,"只读");
        String id=workspace.capture(draft,request).id();
        data.jdbc.update("UPDATE eam_draft SET status='SUBMITTED'");
        assertEquals(409,assertThrows(ResponseStatusException.class,()->workspace.restore(draft,id,request)).getStatusCode().value());
        assertThrows(ResponseStatusException.class,()->workspace.capture(draft,request));
    }

    @Test void restoreAdvancesRevisionWithoutPublishing(){
        var request=new ModelWorkspaceController.Capture(1,"阶段一");
        String id=workspace.capture(draft,request).id();
        assertEquals(1,workspace.history(draft).size());
        assertEquals("原名",workspace.preview(draft,id).name());
        new Modeling(data,relationTypes).edit(com.eam.security.Access.user(),draft,new Modeling.EditDraft(1,"变更",null,null,false));
        assertEquals(412,assertThrows(ResponseStatusException.class,()->workspace.restore(draft,id,request)).getStatusCode().value());
        var restored=workspace.restore(draft,id,new ModelWorkspaceController.Capture(2,null));
        assertEquals(3,restored.revision()); assertEquals("原名",restored.name()); assertEquals("DRAFT",restored.status());
        assertTrue(workspace.space("A", false).graph().nodes().isEmpty());
        assertEquals("PASSED",workspace.validate(draft,3).status());
        workspace.remove(draft,id); assertTrue(workspace.history(draft).isEmpty());
    }
    @Test void scopeRequiresBothHeadquartersAndAdminAndNeverExposesAnotherAuthorsSnapshot(){
        String id=workspace.capture(draft,new ModelWorkspaceController.Capture(1,"阶段一")).id();
        assertEquals(List.of("A"),workspace.spaces());
        assertThrows(ResponseStatusException.class,()->workspace.space("B", false));
        assertThrows(ResponseStatusException.class,()->workspace.space("B", true));
        login("other","A","ADMIN");
        assertEquals(List.of("A","B"),workspace.spaces());
        assertEquals(1,workspace.totals().get(0).drafts());
        assertEquals(0,workspace.totals().get(1).drafts());
        assertEquals(List.of("A"),new ModelWorkspaceController(data,new Modeling(data,relationTypes),"").spaces());
        assertThrows(ResponseStatusException.class,()->workspace.preview(draft,id));
        login("owner","B","ADMIN");
        assertThrows(ResponseStatusException.class,()->workspace.remove(draft,id));
        assertThrows(ResponseStatusException.class,()->workspace.space("A", false));
        login("owner","A","VIEWER");
        assertEquals(403,assertThrows(ResponseStatusException.class,()->workspace.history(draft)).getStatusCode().value());
    }
}
