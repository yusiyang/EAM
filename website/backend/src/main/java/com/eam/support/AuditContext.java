package com.eam.support;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

public final class AuditContext {
    private AuditContext() {}

    private static HttpServletRequest request() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs ? attrs.getRequest() : null;
    }

    public static String ip() {
        var request = request();
        if (request == null) return null;
        String peer = request.getRemoteAddr();
        String real = request.getHeader("X-Real-IP");
        if (("127.0.0.1".equals(peer) || "::1".equals(peer)) && real != null && real.matches("[0-9a-fA-F:.]{3,45}")) return real;
        return peer;
    }

    public static String page() {
        var request = request();
        if (request == null) return null;
        String path = request.getHeader("X-EAM-Page");
        if (path != null && path.matches("/[a-zA-Z0-9/_-]{1,120}(\\?tab=[a-zA-Z0-9_-]{1,64})?")) return path;
        return request.getRequestURI().substring(0, Math.min(256, request.getRequestURI().length()));
    }
}
