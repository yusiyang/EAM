package com.eam.core;

import static org.junit.jupiter.api.Assertions.*;

import com.eam.security.Access.CurrentUser;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class CockpitControllerTest {
    @Test
    void sameCalendarPeriodAndAgeBoundaries() {
        var today = LocalDate.of(2025, 2, 12);
        var s = new CockpitController.Summary(today, Map.of(), 1);
        for (var day : List.of(today, today.plusDays(1), today.minusYears(1), today.minusYears(1).plusDays(1), today.minusMonths(1))) {
            s.event("added", day, "priorAdded");
        }
        assertEquals(1, s.metrics.get("added"));
        assertEquals(1, s.metrics.get("priorAdded"));
        assertEquals(1, s.charts.get("added").get("2025-01"));
        assertEquals(12, s.charts.get("added").size());
        assertEquals("未标注", CockpitController.age("2024-02-31", today));
        assertEquals("5年及以上", CockpitController.age("2020-02-12", today));
        assertEquals("未投产", CockpitController.age("2026-01-01", today));
    }

    @Test
    void scopedBaselineFirstVersionRiskTypesAndExecutedRetirements() {
        var db = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1"));
        db.execute("CREATE TABLE eam_org_scope(org_id varchar,current_baseline_id varchar)");
        db.execute("CREATE TABLE eam_asset(id varchar, org_id varchar, domain varchar, code varchar)");
        db.execute("CREATE TABLE eam_baseline_member(org_id varchar,baseline_id varchar,asset_id varchar,version_number int)");
        db.execute("CREATE TABLE eam_asset_version(org_id varchar,asset_id varchar,version_number int,asset_name varchar,attributes_json varchar,created_at timestamp with time zone)");
        db.execute("CREATE TABLE eam_operation(org_id varchar,collection varchar,status varchar,data_json varchar,risk_severity varchar)");
        db.execute("CREATE TABLE eam_change(org_id varchar,status varchar,author_id varchar)");
        db.execute("CREATE TABLE eam_import_batch(org_id varchar,state varchar)");
        db.execute("CREATE TABLE eam_er_import(org_id varchar,state varchar)");
        db.execute("INSERT INTO eam_change VALUES ('org','PENDING_REVIEW','me'),('org','PENDING_REVIEW','other')");
        db.execute("INSERT INTO eam_org_scope VALUES ('org','current')");
        db.execute("INSERT INTO eam_asset VALUES ('x','org','DATA','code'),('y','org','DATA','y')");
        db.execute("INSERT INTO eam_baseline_member VALUES ('org','current','x',2),('org','old','y',1)");
        db.execute("INSERT INTO eam_asset_version VALUES ('org','x',1,'first','{}','2019-01-01 00:00:00+08'),('org','x',2,'latest','{\"classification\":\"核心涉密\"}',CURRENT_TIMESTAMP),('org','y',1,'old','{}',CURRENT_TIMESTAMP)");
        for (String status : List.of("OPEN", "MITIGATING", "CLOSED")) {
            db.update("INSERT INTO eam_operation VALUES ('org','risks',?,?,'HIGH')",status,"{\"assetId\":\"x\",\"riskType\":\"SECURITY\"}");
        }
        db.execute("INSERT INTO eam_operation VALUES ('other','risks','OPEN','{}','HIGH')");
        var today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        for (String status : List.of("APPROVED", "EXECUTED")) {
            db.update("INSERT INTO eam_operation VALUES ('org','retirements',?,?,NULL)",status,
                    "{\"assetId\":\"x\",\"disposition\":\"DECOMMISSION\",\"effectiveDate\":\"" + (status.equals("EXECUTED") ? today : today.minusMonths(2)) + "\"}");
        }
        var controller = new CockpitController(new CoreData(db, new ObjectMapper()));
        try {
            login("REVIEWER");
            var response = controller.summary(Map.of("domain","DATA","classification","核心涉密"),1);
            var m = (Map<?,?>) response.get("metrics");
            assertEquals(1, m.get("pending"));
            assertEquals(1, m.get("total"));
            assertEquals(2, m.get("open"));
            assertEquals(1, m.get("high"));
            assertEquals(1, m.get("retired"));
            assertEquals(0, m.get("added"));
            assertEquals(Map.of("SECURITY",1), ((Map<?,?>) response.get("charts")).get("riskType"));
            assertEquals(1, response.get("matches"));
            assertEquals(1, controller.assets("",List.of("x","y")).size());
            assertEquals(1, controller.assets("code",null).size());
            login("DESIGNER");
            var restricted = (Map<?,?>) controller.summary(Map.of("domain","BUSINESS"),1).get("metrics");
            assertFalse(restricted.containsKey("pending"));
            assertEquals(0, restricted.get("total"));
        } finally { SecurityContextHolder.clearContext(); db.execute("SHUTDOWN"); }
    }

    private void login(String role) {
        var actor = new CurrentUser("me","me","me",role,"org");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor,null,List.of()));
    }
}
