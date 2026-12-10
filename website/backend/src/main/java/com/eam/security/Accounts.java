package com.eam.security;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.UNAUTHORIZED;
import org.springframework.http.HttpStatus;

import com.eam.security.Access.CurrentUser;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class Accounts {
    static final Set<String> ROLES = Set.of("ADMIN", "REVIEWER", "DESIGNER", "VIEWER");
    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwords;
    private final String dummyHash;
    private final Duration ttl;
    private final SecureRandom random = new SecureRandom();

    Accounts(JdbcTemplate jdbc, PasswordEncoder passwords, @Value("${eam.auth.token-ttl}") String ttl) {
        this.jdbc = jdbc;
        this.passwords = passwords;
        this.dummyHash = passwords.encode(UUID.randomUUID().toString());
        this.ttl = Duration.parse(ttl);
        if (this.ttl.isZero() || this.ttl.isNegative() || this.ttl.compareTo(Duration.ofDays(7)) > 0) {
            throw new IllegalArgumentException("EAM_TOKEN_TTL must be positive and at most seven days");
        }
    }

    record Login(String token, CurrentUser user) {}
    private record Account(CurrentUser user, String passwordHash, boolean active) {}

    Login login(String username, String password) {
        String key = canonicalName(username);
        if (!key.matches("[a-z0-9][a-z0-9._@-]{0,79}") || password == null || passwordBytes(password) > 72) {
            throw badCredentials();
        }
        var account = jdbc.query("SELECT * FROM eam_user WHERE username = ?", (rs, row) ->
                new Account(toUser(rs), rs.getString("password_hash"), rs.getBoolean("active")), key)
                .stream().findFirst().orElse(null);
        boolean matches = passwords.matches(password, account == null ? dummyHash : account.passwordHash());
        if (!matches || account == null || !account.active()) {
            throw badCredentials();
        }
        byte[] entropy = new byte[32];
        random.nextBytes(entropy);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
        jdbc.update("INSERT INTO eam_session (token_hash, user_id, expires_at) VALUES (?, ?, ?)",
                tokenHash(token), account.user().id(), now().plus(ttl));
        return new Login(token, account.user());
    }

    Optional<CurrentUser> authenticate(String token) {
        return jdbc.query("""
                SELECT u.* FROM eam_session s JOIN eam_user u ON u.id = s.user_id
                WHERE s.token_hash = ? AND s.expires_at > ? AND u.active = TRUE
                """, (rs, row) -> toUser(rs), tokenHash(token), now()).stream().findFirst();
    }

    void logout(String token) {
        jdbc.update("DELETE FROM eam_session WHERE token_hash = ?", tokenHash(token));
    }

    @Transactional
    public CurrentUser update(CurrentUser actor, String id, String displayName, String role, Boolean active) {
        var target = jdbc.query("SELECT * FROM eam_user WHERE org_id = ? AND id = ?", (rs, row) -> new Account(toUser(rs), rs.getString("password_hash"), rs.getBoolean("active")), actor.orgId(), id)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
        if (displayName != null && (displayName.isBlank() || displayName.length() > 160)) {
            throw new ResponseStatusException(BAD_REQUEST, "Invalid display name");
        }
        if (role != null && !ROLES.contains(role)) {
            throw new ResponseStatusException(BAD_REQUEST, "Invalid role");
        }
        boolean nextActive = active == null ? target.active() : active;
        if (!nextActive && actor.id().equals(id)) {
            throw new ResponseStatusException(CONFLICT, "You cannot deactivate your own account");
        }
        if (!nextActive && "ADMIN".equals(target.user().role()) && Boolean.FALSE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM eam_user WHERE org_id = ? AND role = 'ADMIN' AND active = TRUE AND id <> ?)", Boolean.class, actor.orgId(), id))) {
            throw new ResponseStatusException(CONFLICT, "At least one active administrator is required");
        }
        jdbc.update("UPDATE eam_user SET display_name = ?, role = ?, active = ? WHERE org_id = ? AND id = ?",
                displayName == null ? target.user().displayName() : displayName.strip(),
                role == null ? target.user().role() : role, nextActive, actor.orgId(), id);
        jdbc.update("""
                INSERT INTO eam_audit (id, org_id, actor_id, action, entity_type, entity_id, occurred_at, details_json)
                VALUES (?, ?, ?, 'USER_UPDATED', 'USER', ?, ?, ?)
                """, UUID.randomUUID().toString(), actor.orgId(), actor.id(), id, now(),
                """
                {"role":"%s","active":%s}
                """.formatted(role == null ? target.user().role() : role, nextActive));
        return jdbc.query("SELECT * FROM eam_user WHERE org_id = ? AND id = ?", (rs, row) -> toUser(rs), actor.orgId(), id).get(0);
    }

    List<CurrentUser> list(String orgId) {
        return jdbc.query("SELECT * FROM eam_user WHERE org_id = ? ORDER BY username",
                (rs, row) -> toUser(rs), orgId);
    }

    @Transactional
    public CurrentUser create(CurrentUser actor, String username, String displayName, String role, String password) {
        var user = insert(actor.orgId(), username, displayName, role, password, 12);
        jdbc.update("""
                INSERT INTO eam_audit (id, org_id, actor_id, action, entity_type, entity_id, occurred_at, details_json)
                VALUES (?, ?, ?, 'USER_CREATED', 'USER', ?, ?, '{}')
                """, UUID.randomUUID().toString(), actor.orgId(), actor.id(), user.id(), now());
        return user;
    }

    CurrentUser insert(String orgId, String username, String displayName, String role, String password, int minimum) {
        String key = canonicalName(username);
        if (!key.matches("[a-z0-9][a-z0-9._@-]{0,79}")) {
            throw new ResponseStatusException(BAD_REQUEST, "Invalid username");
        }
        if (displayName == null || displayName.isBlank() || displayName.length() > 160) {
            throw new ResponseStatusException(BAD_REQUEST, "Invalid display name");
        }
        if (role == null || !ROLES.contains(role)) {
            throw new ResponseStatusException(BAD_REQUEST, "Invalid role");
        }
        if (password == null || password.isBlank() || password.length() < minimum || passwordBytes(password) > 72) {
            throw new ResponseStatusException(BAD_REQUEST,
                    "Password must be at least " + minimum + " characters and at most 72 UTF-8 bytes");
        }
        var user = new CurrentUser(UUID.randomUUID().toString(), key, displayName.strip(), role, orgId);
        try {
            jdbc.update("""
                    INSERT INTO eam_user (id, org_id, username, display_name, role, password_hash, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, user.id(), orgId, key, user.displayName(), role, passwords.encode(password), now());
        } catch (DuplicateKeyException ex) {
            throw new ResponseStatusException(CONFLICT, "Username is unavailable");
        }
        return user;
    }

    static String canonicalName(String username) {
        return username == null ? "" : username.strip().toLowerCase(Locale.ROOT);
    }

    private static CurrentUser toUser(ResultSet rs) throws SQLException {
        return new CurrentUser(rs.getString("id"), rs.getString("username"), rs.getString("display_name"),
                rs.getString("role"), rs.getString("org_id"));
    }

    private static OffsetDateTime now() {
        return OffsetDateTime.now(ZoneOffset.UTC);
    }

    private static int passwordBytes(String password) {
        return password.getBytes(StandardCharsets.UTF_8).length;
    }

    private static ResponseStatusException badCredentials() {
        return new ResponseStatusException(UNAUTHORIZED, "Invalid username or password");
    }

    private static String tokenHash(String token) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(token.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
