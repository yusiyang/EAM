package com.eam.catalog;

import com.eam.security.Access;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReportRemediation {
    private final CatalogService catalog;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    ReportRemediation(CatalogService catalog,JdbcTemplate jdbc,ObjectMapper json) {this.catalog=catalog;this.jdbc=jdbc;this.json=json;}

    @Transactional
    public boolean assign(String assetId,String name,String score,LocalDate deadline) {
        Access.require("ADMIN","DESIGNER");
        var actor=Access.user();String org=actor.orgId();
        jdbc.queryForObject("select id from eam_asset where id=? and org_id=? for update",String.class,assetId,org);
        String prefix="HEALTH-"+assetId+"-";
        var existing=jdbc.queryForList("select id from eam_operation where org_id=? and collection='risks' and code like ? and status<>'CLOSED'",String.class,org,prefix+"%");
        if(!existing.isEmpty())return false;
        String title="健康预警 · "+name.substring(0,Math.min(150,name.length()));
        var risk=catalog.create(CatalogDefinitions.get("risks"),json.valueToTree(Map.of("code",prefix+UUID.randomUUID().toString().substring(0,12),"name",title,
            "data",Map.of("assetId",assetId,"severity","HIGH","riskType","OTHER","owner",actor.displayName(),"dueDate",deadline.toString(),"sourceRef","HEALTH"))));
        catalog.create(CatalogDefinitions.get("remediations"),json.valueToTree(Map.of("code","FIX-"+risk.id(),"name",title,
            "data",Map.of("riskId",risk.id(),"owner",actor.displayName(),"dueDate",deadline.toString(),"correctiveAction","复核健康分 "+score+"，补齐薄弱指标并提交验证。"))));
        return true;
    }
}
