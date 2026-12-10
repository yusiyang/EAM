package com.eam.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class AccountBootstrap implements ApplicationRunner {
    private final Accounts accounts;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final boolean demo;
    private final boolean bootstrap;
    private final String username;
    private final String adminPassword;
    private final String demoPassword;
    private final String orgId;

    AccountBootstrap(Accounts accounts, JdbcTemplate jdbc, TransactionTemplate transaction,
                     @Value("${eam.demo.enabled}") boolean demo,
                     @Value("${eam.bootstrap.enabled}") String bootstrap,
                     @Value("${eam.bootstrap.username}") String username,
                     @Value("${eam.bootstrap.password}") String adminPassword,
                     @Value("${eam.demo.password}") String demoPassword,
                     @Value("${eam.bootstrap.org-id}") String orgId) {
        this.accounts = accounts;
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.demo = demo;
        this.bootstrap = bootstrap.equalsIgnoreCase("auto") ? !adminPassword.isBlank() : Boolean.parseBoolean(bootstrap);
        this.username = username;
        this.adminPassword = adminPassword;
        this.demoPassword = demoPassword;
        this.orgId = orgId;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo && !bootstrap) {
            return;
        }
        if (orgId == null || !orgId.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,35}")) {
            throw new IllegalArgumentException("Invalid EAM_ORG_ID");
        }
        if (demo && demoPassword.isBlank()) {
            throw new IllegalArgumentException("Demo mode requires EAM_DEMO_PASSWORD");
        }
        try {
            seed();
        } catch (DuplicateKeyException concurrentScopeCreation) {
            seed();
        }
    }

    private void seed() {
        transaction.executeWithoutResult(status -> {
            if (!Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM eam_org_scope WHERE org_id = ?)", Boolean.class, orgId))) {
                jdbc.update("INSERT INTO eam_org_scope (org_id) VALUES (?)", orgId);
            }
            jdbc.queryForObject("SELECT org_id FROM eam_org_scope WHERE org_id = ? FOR UPDATE", String.class, orgId);
            if (demo) {
                ensureUser(username, "Administrator", "ADMIN", adminPassword.isBlank() ? demoPassword : adminPassword, 8);
                ensureUser("reviewer", "Architecture Reviewer", "REVIEWER", demoPassword, 8);
                ensureUser("designer", "Architecture Designer", "DESIGNER", demoPassword, 8);
                ensureUser("viewer", "Architecture Viewer", "VIEWER", demoPassword, 8);
            } else if (!Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM eam_user WHERE org_id = ? AND role = 'ADMIN')", Boolean.class, orgId))) {
                ensureUser(username, "Administrator", "ADMIN", adminPassword, 12);
            }
        });
    }

    private void ensureUser(String name, String displayName, String role, String password, int minimum) {
        var existing = accounts.list(orgId).stream()
                .filter(user -> user.username().equals(Accounts.canonicalName(name))).findFirst();
        if (existing.isEmpty()) {
            accounts.insert(orgId, name, displayName, role, password, minimum);
        } else if (!existing.get().role().equals(role)) {
            throw new IllegalArgumentException("Bootstrap username is assigned to another role");
        }
    }
}
