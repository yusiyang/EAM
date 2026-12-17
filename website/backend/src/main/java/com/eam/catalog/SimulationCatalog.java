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
@Transactional
public class SimulationCatalog {
    private final CatalogService catalog;
    private final ObjectMapper json;
    private final JdbcTemplate jdbc;

    SimulationCatalog(CatalogService catalog, ObjectMapper json, JdbcTemplate jdbc) {
        this.catalog = catalog;
        this.json = json;
        this.jdbc = jdbc;
    }

    private CatalogStore.Item create(String collection, String name, String description, Map<String, Object> fields) {
        return catalog.create(CatalogDefinitions.get(collection), json.valueToTree(Map.of(
                "code", "SIM-" + UUID.randomUUID(), "name", name.substring(0, Math.min(190, name.length())),
                "description", description, "data", fields)));
    }

    public String assign(String run, String asset, String title, String severity, String cause, String action, String owner, LocalDate due) {
        Access.require("ADMIN", "DESIGNER");
        var risk = create("risks", title, cause, Map.of("severity", severity, "riskType", "AVAILABILITY", "assetId", asset,
                "sourceRef", "simulation/" + run, "owner", owner, "dueDate", due.toString()));
        var task = create("remediations", title, "仿真工单 " + run, Map.of("riskId",risk.id(), "owner",owner,
                "dueDate",due.toString(), "correctiveAction",action));
        jdbc.update("""
                INSERT INTO eam_inbox(org_id,user_id,message_key,category,title,destination,urgent,occurred_at)
                VALUES(?,?,?,'RISK',?,'/governance?tab=remediations',TRUE,CURRENT_TIMESTAMP)
                """, Access.user().orgId(),owner,"simulation-"+task.id(),task.name());
        return task.id();
    }

    public String archive(String run, String scenario, String baseline, String version, String evidence) {
        Access.require("ADMIN", "DESIGNER");
        var definition = CatalogDefinitions.get("simulation-cases");
        var item = create(definition.collection(), scenario, evidence, Map.of("baselineIds",new String[]{baseline},
                "scenarioRef",run,"algorithmVersion",version));
        for (String step : new String[]{"queue","start","complete"}) {
            var proof = step.equals("complete") ? Map.of("resultRef","simulation/"+run) : Map.of();
            item = catalog.action(definition, item.id(), json.valueToTree(Map.of("revision",item.revision(),
                    "action",step,"evidence",proof,"comment","归档已实施推演 " + run)), null);
        }
        return item.id();
    }
}
