package com.eam.core;

import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 清理源表模板说明行被误发布成 DOMAIN 的历史数据。
 *
 * 只把匹配明确占位名称的领域从所有基线成员关系和关系中移除，不删除导入批次和原始行，
 * 也不修改真实领域资产。幂等执行，重复启动不会产生额外变化。
 */
@Component
class DomainSourceRepair implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(DomainSourceRepair.class);
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    DomainSourceRepair(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    @Override
    public void run(ApplicationArguments args) {
        Integer removed = transactions.execute(status -> {
            List<Map<String, Object>> rows = jdbc.queryForList("""
                    SELECT DISTINCT a.org_id, a.id
                    FROM eam_asset a
                    JOIN eam_asset_version v ON v.org_id = a.org_id AND v.asset_id = a.id
                    WHERE a.domain = 'BUSINESS' AND a.asset_type = 'DOMAIN'
                      AND (v.asset_name LIKE '当前已确认的业务领域名称%'
                           OR v.asset_name LIKE '依据：%'
                           OR v.asset_name LIKE '业务领域编码M19沿用%')
                    """);
            int count = 0;
            for (Map<String, Object> row : rows) {
                String org = String.valueOf(row.get("org_id"));
                String id = String.valueOf(row.get("id"));
                jdbc.update("DELETE FROM eam_relation_version WHERE org_id = ? AND (source_id = ? OR target_id = ?)", org, id, id);
                count += jdbc.update("DELETE FROM eam_baseline_member WHERE org_id = ? AND asset_id = ?", org, id);
            }
            return count;
        });
        if (removed != null && removed > 0) log.info("Domain source repair removed {} invalid domain memberships", removed);
    }
}
