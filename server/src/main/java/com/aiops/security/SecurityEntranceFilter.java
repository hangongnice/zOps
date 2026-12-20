package com.aiops.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 面板安全入口的页面层闸门。
 *
 * <p>{@link AuthInterceptor} 只注册在 {@code /api/**} 上，管不到 {@code /login}、
 * {@code /}、前端路由这些页面请求；这里用 Servlet Filter 覆盖全部路径，
 * 未通过入口许可的页面一律 404，不泄露「入口已启用」这一事实。
 *
 * <p>健康检查、静态资源与公开配置直接放行：反代和登录页本身要加载它们。
 * 只对同源打包部署生效；Vite 开发服务器（5173）的页面不经过本进程，
 * 开发环境如需入口保护，请用后端打包后的站点访问。
 */
@Component
@org.springframework.core.annotation.Order(org.springframework.core.Ordered.HIGHEST_PRECEDENCE + 5)
public class SecurityEntranceFilter extends OncePerRequestFilter {

    private final SecurityEntranceService entrances;
    @org.springframework.beans.factory.annotation.Value("${AIOPS_TEAM_WORKSPACE:false}")
    private boolean teamWorkspace;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.config.MonitoringAccess monitoringAccess;

    public SecurityEntranceFilter(@org.springframework.beans.factory.annotation.Autowired(required = false)
                                  SecurityEntranceService entrances) {
        this.entrances = entrances;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (monitoringAccess != null && monitoringAccess.authorized(request)) return true;
        if (entrances == null || !entrances.enabled()) {
            return true;
        }
        String uri = request.getRequestURI();
        // 健康检查、静态资源、公开配置：入口保护不覆盖这些
        return com.aiops.gateway.GatewayCallbackPath.matches(request.getMethod(),uri)
            || uri.equals("/api/ping")
            || uri.equals("/api/ready")
            || uri.equals("/api/settings/public")
            || uri.equals("/actuator/health")
            || uri.equals("/actuator/health/liveness")
            || uri.equals("/actuator/health/readiness")
            || uri.startsWith("/assets/")
            || uri.startsWith("/public/")
            || uri.equals("/favicon.ico")
            || uri.equals("/favicon-blue.svg")
            || uri.equals("/robots.txt");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        boolean ok = entrances.permits(request);
        SecurityEntranceService.flushGrant(request, response);
        if (!ok) {
            // 统一 404：不告诉扫描者「这里只是少了入口」
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            response.setContentType("text/plain;charset=UTF-8");
            response.getWriter().write("Not Found");
            return;
        }
        if (("GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod()))
                && SecurityEntranceService.isEntrancePath(request.getRequestURI(), entrances.currentEntrance())) {
            response.setHeader("Cache-Control", "no-store");
            String base = request.getContextPath();
            response.sendRedirect((teamWorkspace && base.isEmpty() ? "/team-edition" : base) + "/login");
            return;
        }
        chain.doFilter(request, response);
    }
}
