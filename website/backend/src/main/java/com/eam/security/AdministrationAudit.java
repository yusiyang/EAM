package com.eam.security;

import static com.eam.security.AdministrationStore.*;
import com.eam.security.Access.CurrentUser;
import jakarta.servlet.http.*;
import java.time.Instant;
import java.util.*;
import org.springframework.context.annotation.Bean;
import org.springframework.core.MethodParameter;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.*;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.*;
import org.springframework.web.servlet.handler.MappedInterceptor;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

@ControllerAdvice
class AdministrationAudit implements ResponseBodyAdvice<Object>, HandlerInterceptor {
    private final AdministrationStore store;
    AdministrationAudit(AdministrationStore store) { this.store=store; }
    @Bean MappedInterceptor administrationEvents() {
        return new MappedInterceptor(new String[]{"/api/v1/**"},this);
    }
    @Override public boolean supports(MethodParameter method,Class<? extends HttpMessageConverter<?>> converter) {
        return method.getContainingClass()==SessionController.class && "login".equals(method.getMethod().getName());
    }
    @Override public Object beforeBodyWrite(Object body,MethodParameter method,MediaType type,Class<? extends HttpMessageConverter<?>> converter,ServerHttpRequest request,ServerHttpResponse response) {
        if(body instanceof Accounts.Login session) store.audit(session.user(),"LOGIN",session.user().id(),Map.of(),Map.of());
        return body;
    }
    @Override public boolean preHandle(HttpServletRequest request,HttpServletResponse response,Object handler) {
        String path=String.valueOf(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE));
        if(path.equals("/api/v1/session/login")) return true;
        var user=Access.user();
        if(path.startsWith("/api/v1/attachments")) {
            boolean upload="POST".equals(request.getMethod());
            if(upload && request instanceof MultipartHttpServletRequest multipart && multipart.getFile("file")!=null) {
                long max=Long.parseLong(store.setting(user.orgId(),"upload","5"))*1024*1024;
                require(multipart.getFile("file").getSize()<=max,"文件超过机构上传限制");
            }
            if(!user.role().equals("ADMIN")) checkFileGrant(user,upload?"上传":path.endsWith("/download")?"下载":"查看");
        }
        return true;
    }
    private void checkFileGrant(CurrentUser user,String button) {
        for(var entry:store.entries(user.orgId(),"grant",user.id())) {
            var grant=entry.fields(); if(grant.get("role").isBlank()) return;
            var role=store.get(user.orgId(),"role",grant.get("role")).fields();
            if((!grant.get("until").isBlank() && !Instant.parse(grant.get("until")).isAfter(Instant.now())) ||
                !Arrays.asList(role.get("menus").split(",")).contains("files") || !Arrays.asList(role.get("buttons").split(",")).contains(button))
                throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }
    @Override public void afterCompletion(HttpServletRequest request,HttpServletResponse response,Object handler,Exception exception) {
        String path=String.valueOf(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE));
        if(path.equals("/api/v1/session/login") || path.startsWith("/api/v1/admin/manage/") || path.equals("/api/v1/session/me")) return;
        if ("GET".equals(request.getMethod()) && Set.of("/api/v1/workbench/history", "/api/v1/workbench/alerts", "/api/v1/workbench/messages").contains(path)) return;
        var actor=Access.user();
        String action=switch(path) {
            case "/api/v1/session/logout" -> "LOGOUT";
            case "/api/v1/admin/backups" -> "BACKUP_DOWNLOAD";
            case "/api/v1/attachments/{id}/download" -> "FILE_DOWNLOAD";
            default -> "HTTP_"+request.getMethod();
        };
        Object vars=request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        String id=vars instanceof Map<?,?> map && map.get("id")!=null?map.get("id").toString():actor.id();
        store.audit(actor,action,id.length()<=36?id:actor.id(),Map.of(),Map.of("path",path,"status",response.getStatus()));
    }
}
