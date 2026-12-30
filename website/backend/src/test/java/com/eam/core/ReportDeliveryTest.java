package com.eam.core;

import com.eam.security.Access.CurrentUser;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.net.http.HttpRequest;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import static com.eam.core.ReportDelivery.*;
import static com.eam.core.ReportFiles.*;
import static com.eam.core.ReportSheets.*;
import static org.junit.jupiter.api.Assertions.*;

class ReportDeliveryTest {
    @TempDir Path dir;
    JdbcTemplate jdbc;
    ReportDelivery delivery;
    ReportSheets sheets;
    ReportFiles files;
    int mailCalls;
    CurrentUser admin=new CurrentUser("a","admin","Admin","ADMIN","org"), viewer=new CurrentUser("v","viewer","Viewer","VIEWER","org");
    @BeforeEach void setup() {
        var source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        for(String name:List.of("V1__eam_core","V2__operations","V3__attachment_storage","V4__consulting_model_import","V8__workbench","V10__report_delivery","V11__administration","V12__project_details"))
            new ResourceDatabasePopulator(new ClassPathResource("db/migration/"+name+".sql")).execute(source);
        jdbc=new JdbcTemplate(source);
        jdbc.update("insert into eam_org_scope values('org',null)");
        for(var u:List.of(admin,viewer))jdbc.update("insert into eam_user(id,org_id,username,display_name,role,password_hash,created_at) values(?,'org',?,?,?,'disabled',current_timestamp)",u.id(),u.username(),u.displayName(),u.role());
        jdbc.update("insert into eam_baseline values('b','org',1,null,current_timestamp)");
        jdbc.update("update eam_org_scope set current_baseline_id='b'");
        jdbc.update("insert into eam_asset values('x','org','BUSINESS','ENTITY','ASSET',1)");
        jdbc.update("insert into eam_asset_version values('org','x',1,'=1+1','ACTIVE',?,current_timestamp)","{\"businessDomain\":\"生产\",\"complianceStatus\":\"NON_COMPLIANT\"}");
        jdbc.update("insert into eam_baseline_member values('org','b','x',1)");
        var data=new CoreData(jdbc,new ObjectMapper().findAndRegisterModules());
        var tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        sheets=new ReportSheets(data,new Governance(data,null,null,null,tx));files=new ReportFiles(sheets);
        var env=new MockEnvironment().withProperty("EAM_REPORT_ARCHIVE",dir.toString()).withProperty("EAM_REPORT_MAIL_TOKEN","mock-token")
            .withProperty("EAM_REPORT_MAIL_URL","https://invalid.example").withProperty("EAM_REPORT_MAIL_FROM","no-reply@example.invalid").withProperty("EAM_REPORT_MAIL_V","test@example.invalid");
        delivery=new ReportDelivery(data,sheets,files,tx,env){
            @Override void submitMail(HttpRequest request) throws IOException {
                assertTrue(request.headers().firstValue("Idempotency-Key").isPresent());
                if(++mailCalls==1)throw new IOException("private gateway details");
            }
        };
    }
    Plan plan(String freq,LocalTime from,LocalTime until){return new Plan("test","assets","","csv",freq,"ALL",LocalTime.NOON,from,until,Set.of("v"),Set.of("v"),Set.of("IN_APP","EMAIL"),true);}
    @Test void cyclesAndQuietHours(){
        var now=ZonedDateTime.of(2026,12,31,23,30,0,0,ZONE);
        for(String f:List.of("DAY","WEEK","MONTH","QUARTER","YEAR")){
            var p=plan(f,LocalTime.of(22,0),LocalTime.of(7,0));
            assertEquals(LocalDate.of(2027,1,f.equals("WEEK")?4:1),next(p,now).toLocalDate());
            assertEquals(now.plusDays(1).with(LocalTime.of(7,0)),permitted(p,now));
            assertEquals(now.with(LocalTime.NOON),permitted(p,now.with(LocalTime.NOON)));
        }
    }
    @Test void realSheetsAndFormats() throws Exception {
        for(String kind:TYPES){var sheet=sheets.read(admin,new Filter(kind,null,null,"",""));for(var row:sheet.rows())assertEquals(sheet.columns().size(),row.size());}
        var health=sheets.read(admin,new Filter("health",null,null,"生产",""));assertEquals("高危",health.rows().get(0).get(3));
        assertTrue(sheets.read(viewer,new Filter("assets",null,null,"其他","")).rows().isEmpty());
        assertTrue(new String(encode(health,"csv"),java.nio.charset.StandardCharsets.UTF_8).contains("'=1+1"));
        try(var wb=new org.apache.poi.xssf.usermodel.XSSFWorkbook(new ByteArrayInputStream(encode(health,"xlsx")))){assertEquals("=1+1",wb.getSheetAt(0).getRow(1).getCell(0).getStringCellValue());}
        var tiles=List.of("bar","line","pie","ring","heat","graph","kpi","table").stream().map(t->new Tile(t,"assets","category","资产","","","#c00000",true,22)).toList();
        var board=new Board("test",List.of("VIEWER"),List.of(),tiles);
        String id=delivery.save(admin,new Design<>(null,0,board,null));assertEquals(board,delivery.board(viewer,id));
        assertEquals(1440,ImageIO.read(new ByteArrayInputStream(files.png(viewer,board,null,null,false))).getWidth());
        assertThrows(ResponseStatusException.class,()->delivery.save(viewer,new Design<>(null,0,board,null)));
        delivery.save(admin,new Design<>(id,1,new Board("private",List.of(),List.of(),tiles),null));
        assertThrows(ResponseStatusException.class,()->delivery.board(viewer,id));
    }
    @Test void automaticHealthCreatesOneRiskAndOneTask() throws Exception {
        var factory=new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        var mapper=new ObjectMapper().findAndRegisterModules();
        factory.registerSingleton("jdbc",jdbc);factory.registerSingleton("json",mapper);
        for(String name:List.of("CatalogStore","CatalogWorkflow","CatalogService","ReportRemediation")) {
            var type=Class.forName("com.eam.catalog."+name);
            factory.registerSingleton(name,factory.createBean(type));
        }
        var remediation=factory.getBean(com.eam.catalog.ReportRemediation.class);
        var watch=new ReportHealthWatch(new CoreData(jdbc,mapper),sheets,remediation,new MockEnvironment());
        String asset=UUID.randomUUID().toString();
        jdbc.update("insert into eam_asset values(?,'org','BUSINESS','ENTITY','SECOND',1)",asset);
        jdbc.update("insert into eam_asset_version values('org',?,1,'Demo','ACTIVE','{}',current_timestamp)",asset);
        jdbc.update("delete from eam_baseline_member");
        jdbc.update("insert into eam_baseline_member values('org','b',?,1)",asset);
        jdbc.update("insert into eam_report_health_watch(org_id,owner_id,next_at) values('org','a',current_timestamp)");
        for(int i=0;i<2;i++){watch.scan();jdbc.update("update eam_report_health_watch set next_at=current_timestamp - interval '1' second");}
        assertEquals(1,jdbc.queryForObject("select count(*) from eam_operation where collection='risks'",Integer.class));
        assertEquals(1,jdbc.queryForObject("select count(*) from eam_operation where collection='remediations'",Integer.class));
        assertNull(org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication());
    }
    @Test void tickRetriesOnlyFailedChannelAndRestrictsDownloads() throws Exception {
        delivery.save(admin,new Design<>(null,0,plan("DAY",null,null),null));
        jdbc.update("update eam_report_design set next_at=current_timestamp - interval '1' second");delivery.tick();
        var logs=delivery.history(admin);assertEquals(2,logs.size());assertEquals(1,mailCalls,()->logs.stream().map(e->e.state()+" "+e.fault()).toList().toString());
        var message=logs.stream().filter(e->e.channel().equals("IN_APP")).findFirst().orElseThrow();
        assertEquals("SENT",message.state());assertTrue(logs.stream().anyMatch(e->e.state().equals("RETRY")));
        assertThrows(ResponseStatusException.class,()->delivery.open(admin,message.id()));assertTrue(delivery.open(viewer,message.id()).length>0);
        jdbc.update("update eam_report_delivery set retry_at=current_timestamp - interval '1' second where state='RETRY'");delivery.tick();delivery.tick();
        assertEquals(2,mailCalls);assertEquals(1,jdbc.queryForObject("select count(*) from eam_inbox",Integer.class));
        assertTrue(delivery.history(admin).stream().allMatch(e->e.state().equals("SENT")));
        assertTrue(delivery.history(admin).stream().anyMatch(e->e.opened()!=null));
        assertFalse(jdbc.queryForList("select * from eam_report_delivery").toString().matches("(?s).*(mock-token|example.invalid|private gateway).*"));
    }
}
