package com.aiops.security;

import com.aiops.common.BizException;
import com.aiops.config.AppProperties;
import com.aiops.config.SystemConfigService;
import com.aiops.user.IdentityPolicy;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 面板安全入口：入口凭据、路径校验与页面/API 闸门。
 *
 * <p>不启动容器、不读写真实库：配置用 mock，加密用真实的 SecurityService
 * （AES-GCM，密钥是一段测试串，不落盘）。
 *
 * <p>配置 mock 按 key 存值，入口路径与版本号走同一份 store —— 服务实现读写的是
 * {@code get(KEY)} / {@code setAll(...)}，夹具必须跟真实实现一致，否则断言的是夹具而不是行为。
 */
class SecurityEntranceServiceTest {

    private SystemConfigService config;
    private SecurityService crypto;
    private SecurityEntranceService service;
    private SecurityEntranceFilter filter;
    /** 与真实实现一致的一份键值存储：入口路径 + 版本号。 */
    private final Map<String, String> store = new HashMap<>();

    @BeforeEach
    void setUp() {
        config = mock(SystemConfigService.class);
        crypto = new SecurityService(
            jwtProps("test-secret-for-entrance-0123456789ab"),
            credentialProps("0123456789abcdef0123456789abcdef"));
        service = new SecurityEntranceService(config, crypto, identity(config, true));
        filter = new SecurityEntranceFilter(service);

        store.clear();
        lenient().when(config.get(anyString()))
            .thenAnswer(i -> store.getOrDefault(i.getArgument(0), ""));
        lenient().doAnswer(i -> {
            store.put(i.getArgument(0), i.getArgument(1));
            return null;
        }).when(config).set(anyString(), anyString());
        lenient().doAnswer(i -> {
            Map<String, String> values = i.getArgument(0);
            values.forEach(store::put);
            return null;
        }).when(config).setAll(anyMap());
    }

    private static AppProperties.Jwt jwtProps(String secret) {
        AppProperties.Jwt j = new AppProperties.Jwt();
        j.setSecret(secret);
        j.setTtl(java.time.Duration.ofHours(1));
        return j;
    }

    private static AppProperties.Credential credentialProps(String key) {
        AppProperties.Credential c = new AppProperties.Credential();
        c.setKey(key);
        return c;
    }

    /** 身份策略与配置服务共用同一个 mock：personalMode 才能真的生效。 */
    private static IdentityPolicy identity(SystemConfigService cfg, boolean personal) {
        lenient().when(cfg.personalMode()).thenReturn(personal);
        var identity = new IdentityPolicy(cfg);
        var policy = mock(com.aiops.user.SharedSettingsPolicy.class);
        lenient().when(policy.canWrite(org.mockito.ArgumentMatchers.any(SysUser.class)))
            .thenAnswer(call -> {
                SysUser candidate = call.getArgument(0);
                return "admin".equals(candidate.getUsername()) && Integer.valueOf(1).equals(candidate.getStatus());
            });
        org.springframework.test.util.ReflectionTestUtils.setField(identity, "shared", policy);
        return identity;
    }

    private static SysUser user(String name, String role, int status) {
        SysUser u = new SysUser();
        u.setUsername(name);
        u.setRole(role);
        u.setStatus(status);
        return u;
    }

    private String currentEntrance() {
        return store.getOrDefault(SecurityEntranceService.KEY_ENTRANCE, "");
    }

    private String currentVersion() {
        return store.getOrDefault(SecurityEntranceService.KEY_VERSION, "");
    }

    /** 走一次入口，拿到下发的许可 Cookie 值。 */
    private String grantValue() {
        var enter = new MockHttpServletRequest("GET", "/" + currentEntrance());
        service.permits(enter);
        Object pending = enter.getAttribute(SecurityEntranceService.ATTR_GRANT_COOKIE);
        assertNotNull(pending, "访问正确入口后应发放许可 Cookie");
        return ((jakarta.servlet.http.Cookie) pending).getValue();
    }

    // ==================== 路径校验 ====================

    @Test
    void validEntranceIsNormalizedAndStored() {
        SysUser admin = user("admin", SysUser.ROLE_ADMIN, 1);
        assertEquals("panel-7k2x", service.set(admin, "/panel-7k2x/"));
        assertEquals("panel-7k2x", currentEntrance());
        assertFalse(currentVersion().isEmpty(), "设置入口必须同时写一个随机版本号");
    }

    @Test
    void illegalEntranceRejected() {
        SysUser admin = user("admin", SysUser.ROLE_USER, 1);
        for (String bad : new String[]{
            "a/b", "..", "../etc", "login", "api", "a%2f", "有中文", "1abc", "a b", "x"}) {
            assertThrows(BizException.class, () -> service.set(admin, bad),
                "应当拒绝非法入口：" + bad);
        }
    }

    @Test
    void personalManagerCanManagePanelEntranceButOtherAccountsCannot() {
        assertEquals(403, assertThrows(BizException.class,
            () -> service.set(user("plain", SysUser.ROLE_USER, 1), "panel-a1")).getCode());
        service.set(user("admin", SysUser.ROLE_USER, 1), "panel-a1");
        assertEquals("panel-a1", currentEntrance());

        // 团队版非平台管理员：拒绝
        SystemConfigService teamCfg = mock(SystemConfigService.class);
        Map<String, String> teamStore = new HashMap<>();
        lenient().when(teamCfg.get(anyString()))
            .thenAnswer(i -> teamStore.getOrDefault(i.getArgument(0), ""));
        lenient().doAnswer(i -> {
            teamStore.put(i.getArgument(0), i.getArgument(1));
            return null;
        }).when(teamCfg).set(anyString(), anyString());
        lenient().doAnswer(i -> {
            Map<String, String> values = i.getArgument(0);
            values.forEach(teamStore::put);
            return null;
        }).when(teamCfg).setAll(anyMap());
        SecurityEntranceService teamService =
            new SecurityEntranceService(teamCfg, crypto, identity(teamCfg, false));

        assertThrows(BizException.class,
            () -> teamService.set(user("member", SysUser.ROLE_USER, 1), "panel-b2"));
        // 团队版平台管理员：允许
        teamService.set(user("admin", SysUser.ROLE_ADMIN, 1), "panel-b2");
        assertEquals("panel-b2", teamStore.get(SecurityEntranceService.KEY_ENTRANCE));
    }

    @Test
    void disabledAccountCannotManageEntrance() {
        assertThrows(BizException.class,
            () -> service.set(user("off", SysUser.ROLE_ADMIN, 0), "panel-c3"));
    }

    // ==================== 访问校验 ====================

    @Test
    void disabledEntranceLetsEverythingThrough() {
        assertTrue(service.permits(new MockHttpServletRequest("GET", "/api/auth/login")));
    }

    @Test
    void anonymousLoginBlockedWithoutEntranceGrant() {
        service.set(user("admin", SysUser.ROLE_ADMIN, 1), "panel-7k2x");
        assertFalse(service.permits(new MockHttpServletRequest("GET", "/api/auth/login")),
            "未通过入口时，登录接口不能被匿名直接访问");
        assertTrue(service.permits(new MockHttpServletRequest("GET", "/panel-7k2x")));
    }

    @Test
    void grantCookieIsEncryptedAndHttpOnly() {
        service.set(user("admin", SysUser.ROLE_ADMIN, 1), "panel-7k2x");
        var enter = new MockHttpServletRequest("GET", "/panel-7k2x");
        assertTrue(service.permits(enter));
        var cookie = (jakarta.servlet.http.Cookie)
            enter.getAttribute(SecurityEntranceService.ATTR_GRANT_COOKIE);
        assertNotNull(cookie);
        assertTrue(cookie.isHttpOnly(), "入口许可必须是 HttpOnly");
        assertFalse(cookie.getValue().contains("panel-7k2x"),
            "Cookie 里不能是明文路径：" + cookie.getValue());
    }

    @Test
    void grantCookieIssuedByEntrancePathThenAcceptedElsewhere() {
        service.set(user("admin", SysUser.ROLE_ADMIN, 1), "panel-7k2x");
        String value = grantValue();

        var login = new MockHttpServletRequest("GET", "/api/auth/login");
        login.setCookies(new jakarta.servlet.http.Cookie(SecurityEntranceService.COOKIE, value));
        assertTrue(service.permits(login), "带着有效许可应能进入登录接口");
    }

    @Test
    void oldGrantStopsWorkingAfterEntranceChangesAndReopen() {
        SysUser admin = user("admin", SysUser.ROLE_ADMIN, 1);
        service.set(admin, "panel-7k2x");
        String v1 = currentVersion();
        String value = grantValue();

        // 改成另一个入口后，旧 Cookie 失效
        service.set(admin, "panel-new9");
        var req = new MockHttpServletRequest("GET", "/api/auth/login");
        req.setCookies(new jakarta.servlet.http.Cookie(SecurityEntranceService.COOKIE, value));
        assertFalse(service.permits(req));
        assertNotEquals(v1, currentVersion(), "每次设置都要换版本号");

        // 关掉再用「同一个路径」重开：旧 Cookie 也不能复活
        service.set(admin, "");
        service.set(admin, "panel-7k2x");
        var again = new MockHttpServletRequest("GET", "/api/auth/login");
        again.setCookies(new jakarta.servlet.http.Cookie(SecurityEntranceService.COOKIE, value));
        assertFalse(service.permits(again), "同一路径重开后旧许可必须失效");
    }

    @Test
    void tamperedGrantRejected() {
        service.set(user("admin", SysUser.ROLE_ADMIN, 1), "panel-7k2x");
        var req = new MockHttpServletRequest("GET", "/api/auth/login");
        req.setCookies(new jakarta.servlet.http.Cookie(SecurityEntranceService.COOKIE, "forged-value"));
        assertFalse(service.permits(req));
    }

    // ==================== Filter 闸门 ====================

    @Test
    void wrongEntranceReturns404OnPagesAndApis() throws Exception {
        service.set(user("admin", SysUser.ROLE_ADMIN, 1), "panel-7k2x");

        // 页面路由（不经 /api 拦截器）也必须被挡住：/login、/ 与前端子路由
        for (String path : new String[]{"/login", "/", "/overview", "/api/auth/login"}) {
            var res = new MockHttpServletResponse();
            filter.doFilter(new MockHttpServletRequest("GET", path), res, new MockFilterChain());
            assertEquals(404, res.getStatus(), "未通过入口应 404：" + path);
        }
    }

    @Test
    void correctEntranceRedirectsToLoginAndGrantsCookie() throws Exception {
        service.set(user("admin", SysUser.ROLE_ADMIN, 1), "panel-7k2x");

        var res = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", "/panel-7k2x"), res, new MockFilterChain());
        assertEquals(302, res.getStatus(), "正确入口应跳到登录页");
        assertTrue(String.join("|", res.getHeaders("Set-Cookie"))
            .contains(SecurityEntranceService.COOKIE), "应下发入口许可 Cookie");
    }

    @Test
    void grantedBrowserCanThenReachLoginPage() throws Exception {
        service.set(user("admin", SysUser.ROLE_ADMIN, 1), "panel-7k2x");
        String value = grantValue();

        var req = new MockHttpServletRequest("GET", "/login");
        req.setCookies(new jakarta.servlet.http.Cookie(SecurityEntranceService.COOKIE, value));
        var res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());
        assertEquals(200, res.getStatus(), "带有效许可应能打开登录页");
    }

    @Test
    void healthChecksAndStaticAssetsBypassEntrance() throws Exception {
        service.set(user("admin", SysUser.ROLE_ADMIN, 1), "panel-7k2x");
        for (String path : new String[]{"/api/ping", "/api/ready", "/api/settings/public",
            "/assets/index.js", "/public/logo.svg", "/favicon.ico"}) {
            var res = new MockHttpServletResponse();
            filter.doFilter(new MockHttpServletRequest("GET", path), res, new MockFilterChain());
            assertNotEquals(404, res.getStatus(), "不应拦截：" + path);
        }
    }

    @Test
    void entranceCookieIsMarkedSecureOnHttps() {
        service.set(user("admin", SysUser.ROLE_ADMIN, 1), "panel-7k2x");
        var req = new MockHttpServletRequest("GET", "/panel-7k2x");
        req.setSecure(true);
        assertTrue(service.permits(req));
        var cookie = (jakarta.servlet.http.Cookie)
            req.getAttribute(SecurityEntranceService.ATTR_GRANT_COOKIE);
        assertTrue(cookie.getSecure(), "HTTPS 下许可 Cookie 必须带 Secure");
    }

    // ==================== CLI 恢复 ====================

    @Test
    void startupRestoreOffDisablesEntranceAndRotatesVersion() {
        service.set(user("admin", SysUser.ROLE_ADMIN, 1), "panel-locked");
        String oldVersion = currentVersion();
        assertFalse(oldVersion.isEmpty());

        // 只走本机启动参数这条路径（不经任何 HTTP 接口）
        service.restoreAtStartup("off");

        assertEquals("", currentEntrance(), "off 应关闭入口");
        assertNotEquals(oldVersion, currentVersion(), "恢复也要换版本号，旧许可作废");
        assertFalse(service.permits(new MockHttpServletRequest("GET", "/api/auth/login")) == false,
            "入口关闭后任何路径都放行");
    }

    @Test
    void startupRestoreToNewPathChangesEntrance() {
        service.set(user("admin", SysUser.ROLE_ADMIN, 1), "panel-locked");
        String oldVersion = currentVersion();

        service.restoreAtStartup("panel-new8");

        assertEquals("panel-new8", currentEntrance());
        assertNotEquals(oldVersion, currentVersion());
    }

    @Test
    void startupRestoreRejectsIllegalPath() {
        service.set(user("admin", SysUser.ROLE_ADMIN, 1), "panel-locked");
        assertThrows(BizException.class, () -> service.restoreAtStartup("../etc/passwd"));
        assertEquals("panel-locked", currentEntrance(), "非法路径不能改动现有配置");
    }
}
