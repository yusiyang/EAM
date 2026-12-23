package com.eam.core;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 把能力源表 2.1 已有、但六模型导入时未落库的一级/二级业务能力和源表序号直接回填到现有能力资产。
 *
 * 源表内容以随应用打包的 capability-source-taxonomy.json 为准（由 2.1业务能力清单_V0.7.xlsx 生成），
 * 幂等执行：只补充 level1Name / level2Name / sourceOrder 三个源表属性，不改名称、定义、状态或基线。
 */
@Component
class CapabilitySourceEnricher implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(CapabilitySourceEnricher.class);
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TransactionTemplate transactions;

    CapabilitySourceEnricher(JdbcTemplate jdbc, ObjectMapper json, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.json = json;
        this.transactions = transactions;
    }

    @Override
    public void run(ApplicationArguments args) {
        final Map<String, Map<String, Object>> taxonomy;
        try (InputStream in = new ClassPathResource("capability-source-taxonomy.json").getInputStream()) {
            taxonomy = json.readValue(in, new TypeReference<Map<String, Map<String, Object>>>() {});
        } catch (Exception failure) {
            throw new IllegalStateException("无法读取能力源表层级清单", failure);
        }
        Integer updated = transactions.execute(status -> {
            List<Map<String, Object>> rows = jdbc.queryForList("""
                    SELECT v.org_id, v.asset_id, v.version_number, v.asset_name, v.attributes_json
                    FROM eam_asset_version v
                    JOIN eam_asset a ON a.org_id = v.org_id AND a.id = v.asset_id
                    WHERE a.domain = 'BUSINESS' AND a.asset_type = 'CAPABILITY'
                    """);
            int changed = 0;
            for (Map<String, Object> row : rows) {
                Map<String, Object> source = taxonomy.get(String.valueOf(row.get("asset_name")));
                if (source == null) continue;
                try {
                    JsonNode parsed = json.readTree(String.valueOf(row.get("attributes_json")));
                    if (!(parsed instanceof ObjectNode attrs)) continue;
                    String l1 = String.valueOf(source.get("l1"));
                    String l2 = String.valueOf(source.get("l2"));
                    int order = ((Number) source.get("order")).intValue();
                    if (l1.equals(attrs.path("level1Name").asText())
                            && l2.equals(attrs.path("level2Name").asText())
                            && order == attrs.path("sourceOrder").asInt()) continue;
                    attrs.put("level1Name", l1);
                    attrs.put("level2Name", l2);
                    attrs.put("sourceOrder", order);
                    changed += jdbc.update("""
                            UPDATE eam_asset_version SET attributes_json = ?
                            WHERE org_id = ? AND asset_id = ? AND version_number = ?
                            """, json.writeValueAsString(attrs), row.get("org_id"), row.get("asset_id"), row.get("version_number"));
                } catch (Exception failure) {
                    throw new IllegalStateException("回填能力源表层级失败：" + row.get("asset_name"), failure);
                }
            }
            return changed;
        });
        if (updated != null && updated > 0) log.info("Capability source taxonomy enriched {} asset versions", updated);
    }
}
