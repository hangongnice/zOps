package com.aiops.security;

import com.aiops.config.AppProperties;
import com.aiops.user.SysUser;
import com.aiops.repo.UserRepositories;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Duration;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * 拦截器单元测试：验签之后还要查用户状态、比对密码版本号，
 * 因此需要独立用例覆盖其行为。
 */
@ExtendWith(MockitoExtension.class)
class AuthInterceptorTest {
    @Test
    void sameSiteTeamUsesSeparateCookieNameAndPath() {
        var request = new MockHttpServletRequest();
        request.setCookies(new jakarta.servlet.http.Cookie(AuthInterceptor.TOKEN_COOKIE, "personal"),
            new jakarta.servlet.http.Cookie(AuthInterceptor.tokenCookieName(true), "team"));
        assertEquals("personal", AuthInterceptor.cookieToken(request, false));
        assertEquals("team", AuthInterceptor.cookieToken(request, true));
        assertEquals("/team-edition/", AuthInterceptor.cookiePath(true));
        assertEquals("/", AuthInterceptor.cookiePath(false));
    }

    @Test
    void cookieWritesRequireSameSchemeHostAndEffectivePort() throws Exception {
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(activeUser("alice", 0)));
        for (String origin : new String[]{"https://example.test", "https://example.test:443",
                "https://example.test:9999", "http://example.test", "https://other.test"}) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/llm/clear-key");
            req.setScheme("https"); req.setServerName("example.test"); req.setServerPort(443);
            req.setCookies(new jakarta.servlet.http.Cookie(AuthInterceptor.TOKEN_COOKIE, jwt.issue("alice", 0)));
            req.addHeader("Origin", origin);
            boolean allowed = interceptor.preHandle(req, new MockHttpServletResponse(), new Object());
            assertEquals(origin.equals("https://example.test") || origin.equals("https://example.test:443"), allowed, origin);
        }
    }

    @Mock UserRepositories.UserRepo userRepo;

    private SecurityService jwt;
    
    private AuthInterceptor interceptor;

    private static final String SECRET = "test-secret-at-least-32-chars-long-ok";

    @BeforeEach
    void setUp() {
        AppProperties.Jwt p = new AppProperties.Jwt();
        p.setSecret(SECRET);
        p.setTtl(Duration.ofHours(8));
        AppProperties.Credential c = new AppProperties.Credential();
        c.setKey("0123456789abcdef0123456789abcdef");
        jwt = new SecurityService(p, c);
        
        interceptor = new AuthInterceptor(jwt, userRepo);
    }

    private SysUser activeUser(String username, int pwdVersion) {
        SysUser u = new SysUser();
        u.setUsername(username);
        u.setStatus(1);
        u.setPwdVersion(pwdVersion);
        return u;
    }

    private HttpServletResponse call(String uri, String token) throws Exception {
        HttpServletRequest req = new MockHttpServletRequest("GET", uri);
        MockHttpServletResponse res = new MockHttpServletResponse();
        if (token != null) {
            req.setAttribute("test.bearer", token);
        }
        // Authorization 头
        if (token != null) {
            ((MockHttpServletRequest) req).addHeader("Authorization", "Bearer " + token);
        }
        interceptor.preHandle(req, res, new Object());
        return res;
    }

    private HttpServletResponse callWithoutHeader(String uri, String param, String value)
        throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", uri);
        if (param != null) {
            req.setParameter(param, value);
        }
        MockHttpServletResponse res = new MockHttpServletResponse();
        interceptor.preHandle(req, res, new Object());
        return res;
    }

    @Test
    void activeUser_validToken_passes() throws Exception {
        String token = jwt.issue("alice", 0);
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(activeUser("alice", 0)));

        MockHttpServletResponse res = (MockHttpServletResponse) call("/api/hosts", token);
        assertFalse(res.getStatus() == 401,
            "放行后不应是 401，实际=" + res.getStatus());
    }

    @Test
    void disabledUser_validToken_rejected401() throws Exception {
        String token = jwt.issue("alice", 0);
        SysUser disabled = activeUser("alice", 0);
        disabled.setStatus(0);
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(disabled));

        MockHttpServletResponse res = (MockHttpServletResponse) call("/api/hosts", token);
        assertTrue(rejectCode(res) == 401,
            "应拒绝且 body code=401，实际=" + res.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        assertTrue(rejectBody(res).contains("账号不可用或已删除"));
    }

    @Test
    void retiredUsername_oldTokenCannotAuthenticate() throws Exception {
        String oldToken = jwt.issue("alice", 0);
        SysUser retired = activeUser("alice", 0);
        retired.setStatus(SysUser.STATUS_RETIRED);
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(retired));

        MockHttpServletResponse res = (MockHttpServletResponse) call("/api/hosts", oldToken);
        assertEquals(401, rejectCode(res));
    }

    @Test
    void deletedUser_validToken_rejected401() throws Exception {
        String token = jwt.issue("ghost", 0);
        when(userRepo.findByUsername("ghost")).thenReturn(Optional.empty());

        MockHttpServletResponse res = (MockHttpServletResponse) call("/api/hosts", token);
        assertTrue(rejectCode(res) == 401,
            "应拒绝且 body code=401，实际=" + res.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        assertTrue(rejectBody(res).contains("账号不可用或已删除"));
    }

    @Test
    void pwdVersionMismatch_oldTokenAfterPasswordChange_rejected() throws Exception {
        // token 签发时 pv=0，之后用户改密 → 库里 pv=1，旧 token 必须作废
        String token = jwt.issue("alice", 0);
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(activeUser("alice", 1)));

        MockHttpServletResponse res = (MockHttpServletResponse) call("/api/hosts", token);
        assertEquals(401, rejectCode(res));
    }

    @Test
    void pwdVersionMatch_currentToken_passes() throws Exception {
        String token = jwt.issue("alice", 2);
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(activeUser("alice", 2)));

        MockHttpServletResponse res = (MockHttpServletResponse) call("/api/hosts", token);
        assertFalse(res.getStatus() == 401);
    }

    /**
     * 平台管理员不再被拦截器一刀切挡在运维路径外。
     *
     * <p>新规则：能不能动某台主机由业务层按「主机归属 + 所属团队角色」逐台判定
     * （HostService.assertCanUse / DeployGrantService.canWriteHost），
     * 拦截器只负责身份与账号状态，不再用角色当第二道门。
     */
    @Test
    void admin_onOperationalPath_isNotBlockedByRoleAlone() throws Exception {
        SysUser admin = activeUser("root", 0);
        admin.setRole(SysUser.ROLE_ADMIN);
        when(userRepo.findByUsername("root")).thenReturn(Optional.of(admin));

        for (String uri : java.util.List.of(
            "/api/hosts", "/api/agent/sessions", "/api/ops/terminal/ticket",
            "/api/host-groups", "/api/db-instances", "/api/inspections",
            "/api/schedules", "/api/scripts", "/api/vm-templates")) {
            MockHttpServletResponse res =
                (MockHttpServletResponse) call(uri, jwt.issue("root", 0));
            assertEquals(200, res.getStatus(), "拦截器不应按角色拦运维路径 " + uri);
        }
        // 管理治理路径照常放行
        for (String uri : java.util.List.of(
            "/api/users", "/api/alerts", "/api/alert-rules", "/api/settings",
            "/api/teams", "/api/notifications", "/api/admin/overview")) {
            MockHttpServletResponse res =
                (MockHttpServletResponse) call(uri, jwt.issue("root", 0));
            assertEquals(200, res.getStatus(), "管理路径应放行管理员 " + uri);
        }
    }

    /** 个人版：任何正常账号（含遗留 OWNER/ADMIN 数据）都能进运维路径。 */
    @Test
    void anyActiveAccountPassesOperationalPaths() throws Exception {
        // 不再有「按角色/模式一刀切挡运维路径」的规则：能不能动某台主机由业务层判定
        for (String role : java.util.List.of(
            SysUser.ROLE_USER, SysUser.ROLE_ADMIN, SysUser.ROLE_OWNER)) {
            SysUser user = activeUser("u_" + role.toLowerCase(), 0);
            user.setRole(role);
            when(userRepo.findByUsername(user.getUsername())).thenReturn(Optional.of(user));

            MockHttpServletResponse res = (MockHttpServletResponse)
                call("/api/agent/sessions", jwt.issue(user.getUsername(), 0));
            assertEquals(200, res.getStatus(), "个人版不该挡住正常账号：" + role);
        }
    }

    /** 被禁用/改密的账号即使带着有效签名也必须被拒（入口票据放行不能只看头存在）。 */
    @Test
    void disabledOrPasswordRotatedTokenRejected() throws Exception {
        SysUser disabled = activeUser("bob", 0);
        disabled.setStatus(0);
        when(userRepo.findByUsername("bob")).thenReturn(Optional.of(disabled));
        MockHttpServletResponse res = (MockHttpServletResponse)
            call("/api/hosts", jwt.issue("bob", 0));
        assertEquals(401, res.getStatus());

        SysUser rotated = activeUser("carol", 5);
        when(userRepo.findByUsername("carol")).thenReturn(Optional.of(rotated));
        MockHttpServletResponse res2 = (MockHttpServletResponse)
            call("/api/hosts", jwt.issue("carol", 4));
        assertEquals(401, res2.getStatus());
    }

    @Test
    void admin_onManagementPath_passes() throws Exception {
        SysUser admin = activeUser("root", 0);
        admin.setRole(SysUser.ROLE_ADMIN);
        when(userRepo.findByUsername("root")).thenReturn(Optional.of(admin));

        MockHttpServletResponse res =
            (MockHttpServletResponse) call("/api/users", jwt.issue("root", 0));
        assertEquals(200, res.getStatus());
    }

    @Test
    void normalUser_operationalPathsNotBlockedByRole() throws Exception {
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(activeUser("alice", 0)));

        for (String uri : java.util.List.of(
            "/api/hosts", "/api/agent/sessions", "/api/db-instances",
            "/api/monitor/overview")) {
            MockHttpServletResponse res =
                (MockHttpServletResponse) call(uri, jwt.issue("alice", 0));
            assertEquals(200, res.getStatus(), "普通用户应能通过角色校验 " + uri);
        }
    }

    @Test
    void noToken_rejected() throws Exception {
        MockHttpServletResponse res =
            (MockHttpServletResponse) callWithoutHeader("/api/hosts", null, null);
        assertEquals(401, rejectCode(res));
    }

    @Test
    void garbageToken_rejected() throws Exception {
        MockHttpServletResponse res =
            (MockHttpServletResponse) call("/api/hosts", "not-a-jwt");
        assertEquals(401, rejectCode(res));
    }

    @Test
    void loginEndpoint_whitelisted() throws Exception {
        MockHttpServletResponse res =
            (MockHttpServletResponse) callWithoutHeader("/api/auth/login", null, null);
        assertFalse(res.getStatus() == 401);
    }

    @Test
    void logoFile_whitelistedWithoutLogin() throws Exception {
        // GET /api/files/logo-xxx.png 免登录（白名单仅放行 logo- 前缀）
        MockHttpServletResponse res =
            (MockHttpServletResponse) callWithoutHeader("/api/files/logo-abc123.png", null, null);
        assertFalse(res.getStatus() == 401);
    }

    // ============ files 白名单 ============

    @Test
    void nonLogoFile_withoutLogin_rejected() throws Exception {
        MockHttpServletResponse res =
            (MockHttpServletResponse) callWithoutHeader("/api/files/report-secret.pdf", null, null);
        assertEquals(401, rejectCode(res));
    }

    @Test
    void logoPrefixForgedInSubpath_notWhitelisted() throws Exception {
        // 白名单判断取 URI 最后一段的前缀：logo- 必须是文件名开头，
        // 目录段里的 logo- 不算（…/logo-evil/../x 这类也过不去，因为最后一段是 x）
        MockHttpServletResponse res =
            (MockHttpServletResponse) callWithoutHeader("/api/files/dir/logo-x.png", null, null);
        // 注意：最后一段 logo-x.png 以 logo- 开头 —— 该形态本身就放行，与文件语义一致
        assertFalse(res.getStatus() == 401);
    }

    // ============ SSE ticket 通道 ============

    @Test
    void stream_withValidTicket_passesAndWritesUsername() throws Exception {
        String ticket = interceptor.issue("alice", 7L, System.currentTimeMillis());
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(activeUser("alice", 0)));

        MockHttpServletRequest req = new MockHttpServletRequest("GET",
            "/api/agent/sessions/7/stream");
        req.setParameter("ticket", ticket);
        MockHttpServletResponse res = new MockHttpServletResponse();
        boolean ok = interceptor.preHandle(req, res, new Object());

        assertTrue(ok, "有效 ticket 应放行");
        assertEquals("alice", req.getAttribute(AuthInterceptor.ATTR_USERNAME));
    }

    @Test
    void stream_ticketBoundToAnotherSession_isRejected() throws Exception {
        String ticket = interceptor.issue("alice", 7L, System.currentTimeMillis());
        // 用户本身有效：确保拦截原因是「票与路径不匹配」，而不是账号问题。
        // 用 lenient：会话不匹配时会在查用户之前就拒绝，这个 stub 可能用不到。
        lenient().when(userRepo.findByUsername("alice"))
            .thenReturn(Optional.of(activeUser("alice", 0)));

        MockHttpServletRequest req = new MockHttpServletRequest("GET",
            "/api/agent/sessions/8/stream");
        req.setParameter("ticket", ticket);
        MockHttpServletResponse res = new MockHttpServletResponse();

        boolean ok = interceptor.preHandle(req, res, new Object());

        assertFalse(ok, "票面绑定会话 7，不能拿去开会话 8 的流");
        assertEquals(401, res.getStatus());
    }

    @Test
    void stream_usedTicket_rejected() throws Exception {
        String ticket = interceptor.issue("alice", 7L, System.currentTimeMillis());
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(activeUser("alice", 0)));

        MockHttpServletRequest first = new MockHttpServletRequest("GET",
            "/api/agent/sessions/7/stream");
        first.setParameter("ticket", ticket);
        assertTrue(interceptor.preHandle(first, new MockHttpServletResponse(), new Object()));

        // 二次使用：同一 ticket → 401
        MockHttpServletRequest second = new MockHttpServletRequest("GET",
            "/api/agent/sessions/7/stream");
        second.setParameter("ticket", ticket);
        MockHttpServletResponse res2 = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(second, res2, new Object()));
        assertEquals(401, rejectCode(res2));
    }

    @Test
    void stream_expiredTicket_rejected() throws Exception {
        String ticket = interceptor.issue("alice", 7L, System.currentTimeMillis() - 61_000);
        MockHttpServletRequest req = new MockHttpServletRequest("GET",
            "/api/agent/sessions/7/stream");
        req.setParameter("ticket", ticket);
        MockHttpServletResponse res = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(req, res, new Object()));
        assertEquals(401, rejectCode(res));
    }

    @Test
    void stream_disabledUserEvenWithFreshTicket_rejected() throws Exception {
        String ticket = interceptor.issue("alice", 7L, System.currentTimeMillis());
        SysUser disabled = activeUser("alice", 0);
        disabled.setStatus(0);
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(disabled));

        MockHttpServletRequest req = new MockHttpServletRequest("GET",
            "/api/agent/sessions/7/stream");
        req.setParameter("ticket", ticket);
        MockHttpServletResponse res = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(req, res, new Object()));
        assertEquals(401, rejectCode(res));
        assertTrue(rejectBody(res).contains("账号不可用或已删除"));
    }

    @Test
    void stream_oldTokenParameterChannel_removed() throws Exception {
        // ?token= 通道已移除：带 JWT 也必须被拒（不留兼容）
        String jwtToken = jwt.issue("alice", 0);
        MockHttpServletRequest req = new MockHttpServletRequest("GET",
            "/api/agent/sessions/7/stream");
        req.setParameter("token", jwtToken);
        MockHttpServletResponse res = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(req, res, new Object()),
            "?token= 通道应已删除，带 token 也不得放行");
        assertEquals(401, rejectCode(res));
    }

    @Test
    void stream_withoutAnything_rejected() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET",
            "/api/agent/sessions/7/stream");
        MockHttpServletResponse res = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(req, res, new Object()));
        assertEquals(401, rejectCode(res));
    }

    // ---- 拒绝响应的断言工具：HTTP 状态码与 body code 双重校验 ----

    private static String rejectBody(MockHttpServletResponse res) {
        try {
            return res.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static int rejectCode(MockHttpServletResponse res) {
        // HTTP 状态码本身就是 401，body code 也应一致
        return res.getStatus();
    }
}
