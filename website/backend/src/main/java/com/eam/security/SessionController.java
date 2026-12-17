package com.eam.security;

import com.eam.security.Access.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import java.util.List;

@RestController
@RequestMapping("/api/v1")
class SessionController {
    private final Accounts accounts;

    private final AdministrationStore administration;

    SessionController(Accounts accounts, AdministrationStore administration) {
        this.accounts = accounts;
        this.administration = administration;
    }

    @GetMapping("/session/resources")
    java.util.Map<String,Object> resources() {
        var actor = Access.user();
        if (actor.role().equals("ADMIN")) return java.util.Map.of();
        for (var entry : administration.entries(actor.orgId(),"grant",actor.id())) {
            var grant = entry.fields();
            if (grant.get("role").isBlank()) break;
            var role = administration.get(actor.orgId(),"role",grant.get("role")).fields();
            return java.util.Map.of("menus", role.get("menus").split(","), "until", grant.get("until"));
        }
        return java.util.Map.of();
    }

    record Credentials(String username, String password) {}
    record UserRequest(String username, String displayName, String password, String role) {}

    @PostMapping("/session/login")
    ResponseEntity<Accounts.Login> login(@RequestBody Credentials body) {
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(accounts.login(body.username(), body.password()));
    }

    @GetMapping("/session/me")
    ResponseEntity<CurrentUser> me() {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(Access.user());
    }

    @PostMapping("/session/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(HttpServletRequest request) {
        accounts.logout(SecurityConfig.bearerToken(request));
    }

    @GetMapping("/admin/users")
    List<CurrentUser> users() {
        Access.require("ADMIN");
        return accounts.list(Access.user().orgId());
    }

    @PostMapping("/admin/users")
    @ResponseStatus(HttpStatus.CREATED)
    CurrentUser createUser(@RequestBody UserRequest body) {
        Access.require("ADMIN");
        return accounts.create(Access.user(), body.username(), body.displayName(), body.role(), body.password());
    }

    record UserUpdate(String displayName, String role, Boolean active) {}

    @PatchMapping("/admin/users/{id}")
    CurrentUser updateUser(@PathVariable String id, @RequestBody UserUpdate body) {
        Access.require("ADMIN");
        return accounts.update(Access.user(), id, body.displayName(), body.role(), body.active());
    }
}
