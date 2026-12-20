package com.aiops.security;

import com.aiops.user.SysUser;
import com.aiops.repo.UserRepositories;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * 拦截 /api 下的请求做登录校验，并把用户名放进请求属性供后续使用；
 * 同时给所有响应加上浏览器侧安全头（点击劫持、MIME 嗅探、Referrer 泄漏、XSS 兜底）。
 *
 * <p>这套系统持有全部被管主机的 SSH 凭据，管理台一旦被嵌入第三方页面，
 * 攻击者就能用透明 iframe 诱导管理员点下「批准」——人工审批是最后一道闸门，
 * 必须在浏览器层把它锁死。
 *
 * <p>CSP 里 {@code script-src} 保持严格的 {@code 'self'}：这份系统持有全部被管主机的
 * SSH 凭据，管理台一旦被嵌入第三方页面，攻击者就能用透明 iframe 诱导管理员点下「批准」——
 * 人工审批是最后一道闸门，必须在浏览器层把它锁死。
 */
@Configuration
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class AuthInterceptor implements HandlerInterceptor, WebMvcConfigurer, Filter {
    public static final String ATTR_USERNAME = "aiops.username";
    /** 本次请求已查出的用户实体，供控制器复用，避免同一请求重复查库。 */
    public static final String ATTR_USER = "aiops.user";
    public static final String ATTR_LOGIN_SESSION = "aiops.loginSession";
    private static final String ATTR_ACTIVITY = "aiops.modeActivity";
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.config.ExecutionActivity activity;

    /**
     * 取当前请求的用户：优先使用拦截器已放进请求属性的实体，未命中才查库。
     * 缓存生命周期仅限本次请求，账号禁用、改密等变更仍在下一个请求立即生效。
     */
    public static SysUser currentUser(HttpServletRequest req, UserRepositories.UserRepo repo) {
        Object cached = req.getAttribute(ATTR_USER);
        if (cached instanceof SysUser user) {
            return user;
        }
        String username = (String) req.getAttribute(ATTR_USERNAME);
        if (username == null || username.isBlank()) {
            return null;
        }
        SysUser user = repo.findByUsername(username).orElse(null);
        if (user != null) {
            req.setAttribute(ATTR_USER, user);
        }
        return user;
    }

    /** 承载登录令牌的 HttpOnly Cookie 名；前端脚本读不到它。 */
    public static final String TOKEN_COOKIE = "aiops_token";
    @org.springframework.beans.factory.annotation.Value("${AIOPS_TEAM_WORKSPACE:false}")
    private boolean teamWorkspace;

    public static String tokenCookieName(boolean teamWorkspace) {
        return teamWorkspace ? "aiops_team_token" : TOKEN_COOKIE;
    }

    public static String cookiePath(boolean teamWorkspace) {
        return teamWorkspace ? "/team-edition/" : "/";
    }

    public static String cookieToken(HttpServletRequest req, boolean teamWorkspace) {
        jakarta.servlet.http.Cookie[] cookies = req.getCookies();
        if (cookies == null) {
            return null;
        }
        for (jakarta.servlet.http.Cookie c : cookies) {
            if (tokenCookieName(teamWorkspace).equals(c.getName()) && c.getValue() != null && !c.getValue().isBlank()) {
                return c.getValue();
            }
        }
        return null;
    }

    private static boolean isStateChanging(String method) {
        return !("GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method)
            || "OPTIONS".equalsIgnoreCase(method));
    }

    /** 严格比较 Origin 三元组；公开反代地址由服务端的 forwarded-header 配置解析。 */
    private static boolean allowedCookieSource(HttpServletRequest req) {
        String origin = req.getHeader("Origin");
        if (origin != null) return originMatches(req, origin);
        String referer = req.getHeader("Referer");
        if (referer != null) return originMatches(req, referer);
        String site = req.getHeader("Sec-Fetch-Site");
        return site == null || "same-origin".equals(site) || "none".equals(site);
    }

    private static boolean originMatches(HttpServletRequest req, String origin) {
        try {
            java.net.URI u = java.net.URI.create(origin);
            String host = u.getHost();
            if (host == null) {
                return false;
            }
            int port = u.getPort() >= 0 ? u.getPort()
                : "https".equalsIgnoreCase(u.getScheme()) ? 443 : 80;
            return host.equalsIgnoreCase(req.getServerName())
                && req.getScheme().equalsIgnoreCase(u.getScheme())
                && port == req.getServerPort();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static final String CSP = String.join("; ",
        "default-src 'self'",
        // 不放开 'unsafe-inline'：这是防 XSS 的最后一道纵深防御。
        // 早期的 index.html 有一段内联防闪白脚本，现在已经没有了（构建产物里也没有内联脚本），
        // Vue 的模板事件是编译期 addEventListener，不产生内联属性，
        // 因此完全可以去掉。去掉之后，即使某处的 HTML 净化再次漏网，payload 也无法执行。
        "script-src 'self'",
        "style-src 'self' 'unsafe-inline'",
        "img-src 'self' data:",
        "font-src 'self' data:",
        "connect-src 'self'",
        "object-src 'none'",
        "base-uri 'self'",
        "form-action 'self'",
        "frame-ancestors 'none'");
    public static final long TTL_MS = 60 * 1000L;

    private final SecurityService jwt;
    private final UserRepositories.UserRepo userRepo;
    private final TokenRevocationService revocations;
    /** 可选装配：单元测试里没有配置服务，按企业版（严格）处理。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    com.aiops.config.SystemConfigService systemConfig;
    private final SecureRandom random = new SecureRandom();
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.config.MonitoringAccess monitoringAccess;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.upload.UploadFrequencyLimiter uploadFrequencyLimiter;
    private TicketStore tickets = new InMemoryTicketStore();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTicketStore(TicketStore tickets) {
        this.tickets = tickets;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public AuthInterceptor(SecurityService jwt, UserRepositories.UserRepo userRepo,
                           TokenRevocationService revocations) {
        this.jwt = jwt;
        this.userRepo = userRepo;
        this.revocations = revocations;
    }

    /** Used by unit tests that exercise tickets or security headers in isolation. */
    public AuthInterceptor(SecurityService jwt, UserRepositories.UserRepo userRepo) {
        this(jwt, userRepo, null);
    }

    // ---------------- SSE 一次性 ticket ----------------
    // EventSource 不能携带 Authorization 头；若在 URL 中放 token，会暴露在浏览器历史、
    // 框架日志和反向代理 access log 中。因此建流前先换一个 60 秒过期、用后即焚的 ticket。

    /** 保存 username：放行时写入请求属性，作为身份来源。 */
    public enum TicketPurpose { SSE_SESSION, SSH_TERMINAL, VM_CONSOLE, NOTIFICATION }

    public record LoginSession(String fingerprint, long expiresAt, int pwdVersion) { }

    public record TicketEntry(String username, Long sessionId, long expiresAtMs, TicketPurpose purpose,
                              LoginSession loginSession) {
        public TicketEntry(String username, Long sessionId, long expiresAtMs, TicketPurpose purpose) {
            this(username, sessionId, expiresAtMs, purpose, null);
        }

        public TicketEntry(String username, Long sessionId, long expiresAtMs) {
            this(username, sessionId, expiresAtMs, TicketPurpose.SSE_SESSION);
        }
    }

    /** 签发 32 字节 hex ticket。 */
    public String issue(String username, Long sessionId, long nowMillis) {
        return issue(username, sessionId, nowMillis, TicketPurpose.SSE_SESSION);
    }

    public String issue(String username, Long sessionId, long nowMillis, TicketPurpose purpose) {
        return issue(username, sessionId, nowMillis, purpose, null);
    }

    public String issue(String username, Long sessionId, long nowMillis, TicketPurpose purpose, LoginSession loginSession) {
        // 签发时顺带清理过期条目，避免无人换票的条目长期留在 Map 中。
        purgeExpired(nowMillis);

        TicketEntry entry = new TicketEntry(username, sessionId, nowMillis + TTL_MS, purpose, loginSession);
        byte[] buf = new byte[32];
        for (int attempt = 0; attempt < 3; attempt++) {
            random.nextBytes(buf);
            String ticket = HexFormat.of().formatHex(buf);
            if (tickets.store(ticket, entry, TTL_MS)) return ticket;
        }
        throw new IllegalStateException("无法分配一次性票据");
    }

    /**
     * 校验并消费：存在、未过期、未使用才有效；有效则立即删除（一次性）并返回条目，
     * 否则返回 null。
     */
    public TicketEntry redeem(String ticket, long nowMillis) {
        return redeem(ticket, nowMillis, TicketPurpose.SSE_SESSION);
    }

    public TicketEntry redeem(String ticket, long nowMillis, TicketPurpose purpose) {
        return tickets.redeem(ticket, nowMillis, purpose);
    }

    /** 惰性清理过期条目；ticket 生命周期极短，每次签发顺带扫一遍成本可忽略。 */
    public void purgeExpired(long nowMillis) {
        tickets.purgeExpired(nowMillis);
    }

    /** 仅测试可见。 */
    int sizeForTest() {
        return ((InMemoryTicketStore) tickets).size();
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler)
        throws Exception {
        String uri = req.getRequestURI();
        if (com.aiops.gateway.GatewayCallbackPath.matches(req.getMethod(),uri)) return true;
        if (monitoringAccess != null && monitoringAccess.authorized(req)) return true;

        // 安全入口由 SecurityEntranceFilter 在全部路径上统一把关（含页面路由），
        // 这里不再重复判断，避免同一请求被拦两次、或 api 与页面口径漂移。

        // Logout may be called with an expired cookie, but a cross-origin site must not
        // be able to revoke a browser session by submitting a form.
        if (uri.equals("/api/auth/logout") && cookieToken(req, teamWorkspace) != null
                && req.getHeader("Authorization") == null && isStateChanging(req.getMethod())) {
            if (!allowedCookieSource(req)) {
                return reject(res, 403, "跨站请求被拒绝");
            }
        }

        if (uri.startsWith("/api/auth/login") || uri.equals("/api/auth/token") || uri.equals("/api/auth/register")
            // 注册验证码与找回密码都是未登录用户的前置步骤，必须公开
            || uri.startsWith("/api/auth/captcha")
            || uri.equals("/api/auth/logout")
            || uri.equals("/api/auth/email-code")
            || uri.equals("/api/auth/reset-code")
            || uri.equals("/api/auth/reset-password")
            || uri.startsWith("/api/ping")
            // 就绪探针也要免登录：负载均衡器与反代没有登录态，
            // 要靠它判断「这个实例能不能接流量」。
            || uri.startsWith("/api/ready")
            || uri.startsWith("/api/settings/public")

            // files 白名单仅放行 logo- 前缀文件（FileStorageService.saveIcon
            // 生成的存储名固定为 logo-<uuid>.<ext>），其余文件均需登录，
            // 避免上传目录中的其他文件被匿名访问。
            || (uri.startsWith("/api/files/") && "GET".equalsIgnoreCase(req.getMethod())
                && lastSegment(uri).startsWith("logo-"))) {
            return true;
        }

        String header = req.getHeader("Authorization");
        boolean fromCookie = false;
        if (header == null || !header.startsWith("Bearer ")) {
            // 令牌走 HttpOnly Cookie：前端不再把它放进 localStorage，
            // 页面上的脚本即使跑起来也读不到。Header 仍然优先，
            // 方便脚本、测试和第三方 API 调用。
            String c = cookieToken(req, teamWorkspace);
            if (c != null) {
                header = "Bearer " + c;
                fromCookie = true;
            }
        }
        if (header != null && header.startsWith("Bearer ")) {
            String token = header.substring(7);
            if (token == null || token.isBlank()) {
                return reject(res, 401, "缺少 Authorization Bearer token");
            }
            SecurityService.VerifiedToken verified = jwt.verifyFull(token);
            if (verified == null || verified.username().isEmpty()) {
                return reject(res, 401, "token 无效或已过期");
            }
            String fingerprint = TokenRevocationService.fingerprint(token);
            if (revocations != null && revocations.isRevokedFingerprint(fingerprint)) {
                return reject(res, 401, "登录状态已退出，请重新登录");
            }

            // Cookie 认证的写请求做一次同源校验：
            // SameSite=Lax 已经挡住绝大多数跨站提交，这一层是给老浏览器兜底。
            if (fromCookie && isStateChanging(req.getMethod())) {
                if (!allowedCookieSource(req)) {
                    return reject(res, 403, "跨站请求被拒绝");
                }
            }

            // 验签通过后查库：用户被禁用/删除后立即失效；
            // pv 与当前 pwd_version 不一致说明签发后改过密码，旧 token 作废。
            // 该拦截器是所有 /api 的必经路径，只做一次按唯一键的查询，保持轻量。
            SysUser user = userRepo.findByUsername(verified.username()).orElse(null);
            if (user == null || user.getStatus() == null || user.getStatus() != 1) {
                return reject(res, 401, "账号不可用或已删除");
            }
            int userPv = user.getPwdVersion() == null ? 0 : user.getPwdVersion();
            if (userPv != verified.pwdVersion()) {
                return reject(res, 401, "token 无效或已过期");
            }

            // 管理员账号只用于管理后台：主机与诊断接口一律拒绝，避免管理身份被
            // 用来绕过「主机归属」等业务约束。普通用户不受影响。
            if (personalMode() && (uri.equals("/api/teams") || uri.startsWith("/api/teams/"))
                    && (isStateChanging(req.getMethod()) || uri.equals("/api/teams/invitable-users"))) {
                return reject(res, 403, "个人版未启用团队管理");
            }
            if (Integer.valueOf(1).equals(user.getMustChangePassword()) && isStateChanging(req.getMethod())
                    && !uri.equals("/api/users/me/password") && !uri.equals("/api/auth/logout")) {
                return reject(res, 403, "请先在账号设置中修改初始密码");
            }
            if (activity != null && isStateChanging(req.getMethod()) && !uri.equals("/api/system/mode")
                    && req.getAttribute(ATTR_ACTIVITY) == null) {
                req.setAttribute(ATTR_ACTIVITY, activity.begin());
            }
            // 个人版没有角色概念：任何已启用的账号都是普通用户，按账号/资产归属隔离，
            // 不再有「只允许某个所有者登录」这道门。
            // 团队版的平台管理员也不再被整体挡在运维路径外：他能不能动某台主机，
            // 由主机归属与团队资产授权逐台判定（HostService.assertCanUse），
            // 不在这里用角色一刀切。

            req.setAttribute(ATTR_USERNAME, verified.username());
            req.setAttribute(ATTR_USER, user);
            req.setAttribute(ATTR_LOGIN_SESSION, new LoginSession(fingerprint, verified.expiresAt(), verified.pwdVersion()));
            if (uploadFrequencyLimiter != null && "POST".equals(req.getMethod())
                    && java.util.Set.of("/api/upload/init", "/api/files/logo", "/api/ops/files/upload").contains(uri)
                    && req.getAttribute("aiops.uploadRateChecked") == null) {
                uploadFrequencyLimiter.check(user.getId());
                req.setAttribute("aiops.uploadRateChecked", true);
            }
            return true;
        }

        // SSE 鉴权走 ticket：EventSource 不能携带 Authorization 头，若用 ?token=
        // 会把长期有效的 token 暴露在浏览器历史、框架日志和代理日志中，泄露即接管会话。
        // 因此建流前先 POST /stream-ticket 换取一次性 ticket（60 秒过期、用后即焚），
        // 不保留 ?token= 通道。
        if (uri.endsWith("/stream")) {
            TicketEntry entry =
                redeem(req.getParameter("ticket"), System.currentTimeMillis());
            if (entry == null) {
                return reject(res, 401, "ticket 无效或已过期");
            }
            // 票面绑定的会话必须与路径一致：同一用户的票也不能挪到别的会话。
            Long pathSessionId = sessionIdOf(uri);
            if (pathSessionId != null && !pathSessionId.equals(entry.sessionId())) {
                return reject(res, 401, "ticket 与目标会话不匹配");
            }
            SysUser user = userRepo.findByUsername(entry.username()).orElse(null);
            if (user == null || user.getStatus() == null || user.getStatus() != 1) {
                return reject(res, 401, "账号不可用或已删除");
            }
            // 个人版放行任何正常账号（入口票据只证明"能建流"，权限仍在会话层按归属判定）
            req.setAttribute(ATTR_USERNAME, entry.username());
            req.setAttribute(ATTR_USER, user);
            return true;
        }

        return reject(res, 401, "缺少 Authorization Bearer token");
    }

    /**
     * 首次改密前仍允许访问的接口。
     *
     * <p>只放行「改密本身」与「我是谁」—— 否则用户连界面都进不去，
     * 也就无法完成那个被要求的改密动作。
     */
    private static String lastSegment(String uri) {        int idx = uri.lastIndexOf('/');
        return idx < 0 ? "" : uri.substring(idx + 1);
    }

    /** 个人版不区分管理员与运维：同一个账号既要能管平台，也要能进终端。 */
    private boolean personalMode() {
        return systemConfig != null && systemConfig.personalMode();
    }

    /** 从 /api/agent/sessions/{id}/stream 里取出会话 id；取不到返回 null（交给后续鉴权兜底）。 */
    private static Long sessionIdOf(String uri) {
        String[] parts = uri.split("/");
        if (parts.length < 2) {
            return null;
        }
        try {
            return Long.parseLong(parts[parts.length - 2]);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private boolean reject(HttpServletResponse res, int code, String msg) throws IOException {
        // 认证失败返回 HTTP 401，前端 axios 拦截器可直接按状态码跳转登录；
        // body 结构保持不变。
        res.setStatus(code);
        res.setContentType("application/json;charset=UTF-8");
        res.getWriter().write("{\"code\":" + code + ",\"message\":\"" + msg + "\",\"data\":null}");
        return false;
    }

    /** 把登录拦截器挂到 /api 路径上。 */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/**");
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
        throws IOException, ServletException {

        HttpServletResponse res = (HttpServletResponse) response;
        res.setHeader("Content-Security-Policy", CSP);
        res.setHeader("X-Frame-Options", "DENY");
        res.setHeader("X-Robots-Tag", "noindex, nofollow, noarchive");
        res.setHeader("X-Content-Type-Options", "nosniff");
        res.setHeader("Referrer-Policy", "no-referrer");
        // 语音输入已恢复：浏览器只在同源页面里调用 getUserMedia，因此只放行 self，
        // 仍然禁止第三方 iframe 借用麦克风。摄像头与定位没有任何功能使用，保持全禁。
        res.setHeader("Permissions-Policy",
            "camera=(), microphone=(self), geolocation=()");

        if (isHttps((HttpServletRequest) request)) {
            res.setHeader("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
        }

        HttpServletRequest req = (HttpServletRequest) request;
        try {
        // 头像只收原始图片；在 MVC 为 multipart 分配大文件临时空间前拒绝它。
        if ("/api/users/me/avatar".equals(req.getRequestURI()) && req.getContentType() != null
                && req.getContentType().toLowerCase(java.util.Locale.ROOT).startsWith("multipart/")) {
            reject(res, 415, "请直接上传 JPG 或 PNG 图片");
            return;
        }
        if (req.getRequestURI().startsWith("/api/") && isStateChanging(req.getMethod())
                && (java.util.Set.of("/api/files/logo", "/api/ops/files/upload").contains(req.getRequestURI())
                || req.getContentType() != null && req.getContentType().toLowerCase(java.util.Locale.ROOT).startsWith("multipart/"))) {
            try {
                if (!preHandle(req, res, null)) return;
                Object authenticated = req.getAttribute(ATTR_USER);
                // 品牌 logo 属「本机面板设置」：个人版任一启用账号都能改，团队版只由平台管理员改
                if ("/api/files/logo".equals(req.getRequestURI()) && authenticated instanceof SysUser user) {
                    boolean allowed = systemConfig == null
                        ? SysUser.ROLE_ADMIN.equals(user.getRole())
                        : systemConfig.personalMode() || SysUser.ROLE_ADMIN.equals(user.getRole());
                    if (!allowed) {
                        reject(res, 403, "只有管理员可以修改 logo");
                        return;
                    }
                }
            } catch (com.aiops.common.BizException e) {
                res.setStatus(e.getCode()); res.setContentType("application/json;charset=UTF-8");
                if (e.getCode() == 429) res.setHeader("Retry-After", "60");
                res.getWriter().write(new tools.jackson.databind.ObjectMapper().writeValueAsString(
                    java.util.Map.of("code", e.getCode(), "message", e.getMessage())));
                return;
            } catch (Exception e) { throw new ServletException("上传认证失败", e); }
        }
        chain.doFilter(request, response);
        }
        finally {
            if (req.getAttribute(ATTR_ACTIVITY) instanceof com.aiops.config.ExecutionActivity.Permit permit) {
                permit.close();
                req.removeAttribute(ATTR_ACTIVITY);
            }
        }
    }

    private static boolean isHttps(HttpServletRequest req) {
        // 转发头由 Spring/Tomcat 的 forward-headers-strategy 处理后再看 req.isSecure()。
        // 直接信任原始 X-Forwarded-Proto 会让对外直连的客户端伪造 HTTPS 语义。
        return req.isSecure();
    }
}
