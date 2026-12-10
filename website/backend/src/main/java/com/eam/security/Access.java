package com.eam.security;

import java.util.Arrays;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

public final class Access {
    private Access() {}

    public record CurrentUser(String id, String username, String displayName, String role, String orgId) {}

    public static CurrentUser user() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof CurrentUser currentUser) {
            return currentUser;
        }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
    }

    public static void require(String... roles) {
        var currentUser = user();
        if (Arrays.stream(roles).noneMatch(currentUser.role()::equals)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Role does not allow this operation");
        }
    }
}
