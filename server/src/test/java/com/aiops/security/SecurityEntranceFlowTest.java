package com.aiops.security;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.aiops.config.SystemConfigService;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 面板安全入口的完整链路（MockMvc + H2）。
 *
 * <p>覆盖：匿名页面与认证接口 404、正确入口拿到许可后能正常登录、已有登录态不被
 * 入口变更打断、伪造/撤销/停用/改密的令牌不能绕过、个人版普通账号能管入口而
 * 团队版普通成员 403、公开配置里不含入口路径。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SecurityEntranceFlowTest {

    private static final String PASSWORD = "Entrance-flow-2026.";

    @Autowired MockMvc mvc;
    @Autowired UserRepositories.UserRepo userRepo;
    @Autowired SystemConfigService config;
    @Autowired SecurityService jwt;
    @Autowired com.aiops.audit.AuditQueryService audit;
    @Autowired ObjectMapper mapper;
    @Autowired SecurityEntranceService entrances;
    @Autowired TokenRevocationService revocations;

    @AfterEach
    void restoreConfig() {
        config.setAll(java.util.Map.of(SecurityEntranceService.KEY_ENTRANCE, "",
            SecurityEntranceService.KEY_VERSION, "", SystemConfigService.KEY_DEPLOYMENT_MODE, ""));
    }

    @BeforeEach
    void setup() {
        userRepo.deleteAll();
        config.set(SecurityEntranceService.KEY_ENTRANCE, "");
        config.set(SecurityEntranceService.KEY_VERSION, "");
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "personal");
        config.set(SystemConfigService.KEY_REGISTRATION_ENABLED, "false");

        var manager = userRepo.saveAndFlush(user("panel_admin", SysUser.ROLE_USER));
        config.set(com.aiops.config.PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY, manager.getId().toString());
        userRepo.save(user("plain_user", SysUser.ROLE_USER));
    }

    private static SysUser user(String username, String role) {
        SysUser u = new SysUser();
        u.setUsername(username);
        u.setNickname(username);
        u.setRole(role);
        u.setStatus(1);
        u.setPassword(new BCryptPasswordEncoder().encode(PASSWORD));
        return u;
    }

    /** 开启入口并拿到当前浏览器可用的许可 Cookie 值。 */
    private String enableEntrance(String path) throws Exception {
        var res = mvc.perform(post("/api/settings/entrance")
                .contentType("application/json")
                .cookie(jwtCookie(jwt.issue("panel_admin")))
                .content(mapper.writeValueAsString(java.util.Map.of("path", path))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.enabled").value(true))
            .andReturn();
        var cookie = res.getResponse().getCookie(SecurityEntranceService.COOKIE);
        assertTrue(cookie != null, "启用入口后应给当前浏览器下发许可 Cookie");
        return cookie.getValue();
    }

    private jakarta.servlet.http.Cookie jwtCookie(String token) {
        return new jakarta.servlet.http.Cookie("aiops_token", token);
    }

    @Test
    void anonymousPageAndAuthApiAre404UntilEntranceVisited() throws Exception {
        enableEntrance("panel-7k2x");

        mvc.perform(get("/login")).andExpect(status().isNotFound());
        mvc.perform(get("/")).andExpect(status().isNotFound());
        mvc.perform(get("/api/auth/login")).andExpect(status().isNotFound());

        // 健康检查与公开配置不受入口影响
        mvc.perform(get("/api/ping")).andExpect(status().isOk());
        mvc.perform(get("/api/settings/public")).andExpect(status().isOk());
    }

    @Test
    void correctEntranceUnlocksLoginAndThenRealLoginSucceeds() throws Exception {
        enableEntrance("panel-7k2x");
        String grant = grantCookieValue();

        // 访问正确入口：跳登录页并下发许可
        mvc.perform(get("/panel-7k2x"))
            .andExpect(status().is3xxRedirection());

        // 带许可访问登录页
        mvc.perform(get("/login")
                .cookie(new jakarta.servlet.http.Cookie(SecurityEntranceService.COOKIE, grant)))
            .andExpect(status().isOk());

        // 带许可调用真实登录接口：正常账号能登录并拿到会话 Cookie
        var login = mvc.perform(post("/api/auth/login")
                .cookie(new jakarta.servlet.http.Cookie(SecurityEntranceService.COOKIE, grant))
                .contentType("application/json")
                .content(mapper.writeValueAsString(java.util.Map.of(
                    "username", "plain_user",
                    "password", PASSWORD))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.username").value("plain_user"))
            .andReturn();
        // 登录成功：返回会话 Cookie，后续请求带着它即可
        assertTrue(login.getResponse().getCookie("aiops_token") != null, "登录应下发会话 Cookie");
    }

    private String grantCookieValue() throws Exception {
        var res = mvc.perform(post("/api/settings/entrance")
                .cookie(jwtCookie(jwt.issue("panel_admin")))
                .contentType("application/json")
                .content(mapper.writeValueAsString(java.util.Map.of("path", "panel-7k2x"))))
            .andExpect(status().isOk())
            .andReturn();
        return res.getResponse().getCookie(SecurityEntranceService.COOKIE).getValue();
    }

    @Test
    void existingLoginKeepsWorkingAfterEntranceChange() throws Exception {
        String grant = enableEntrance("panel-7k2x");
        String token = jwt.issue("plain_user");
        // 入口启用后，已登录会话照常可用：不必重新走入口
        mvc.perform(get("/api/auth/me").cookie(jwtCookie(token)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.username").value("plain_user"));
        // 带许可也一样
        mvc.perform(get("/api/auth/me")
                .cookie(jwtCookie(token))
                .cookie(new jakarta.servlet.http.Cookie(SecurityEntranceService.COOKIE, grant)))
            .andExpect(status().isOk());
    }

    @Test
    void forgedRevokedDisabledOrRotatedTokenCannotBypassEntrance() throws Exception {
        String grant = enableEntrance("panel-7k2x");

        // 伪造签名
        mvc.perform(get("/api/auth/me").cookie(jwtCookie("forged.token")))
            .andExpect(status().isNotFound());
        mvc.perform(get("/api/users/me").cookie(jwtCookie("forged.token"))
                .cookie(new jakarta.servlet.http.Cookie(SecurityEntranceService.COOKIE, grant)))
            .andExpect(status().isUnauthorized());

        String revoked = jwt.issue("plain_user");
        revocations.revoke(revoked);
        mvc.perform(get("/api/users/me").cookie(jwtCookie(revoked)))
            .andExpect(status().isNotFound());

        // 账号被停用
        SysUser disabled = userRepo.findByUsername("plain_user").orElseThrow();
        disabled.setStatus(0);
        userRepo.save(disabled);
        mvc.perform(get("/api/auth/me").cookie(jwtCookie(jwt.issue("plain_user"))))
            .andExpect(status().isNotFound());
        disabled.setStatus(1);
        userRepo.save(disabled);

        // 改密后旧令牌失效（pwdVersion 不匹配）
        int newPv = disabled.getPwdVersion() == null ? 0 : disabled.getPwdVersion();
        disabled.setPwdVersion(newPv + 1);
        userRepo.save(disabled);
        mvc.perform(get("/api/auth/me").cookie(jwtCookie(jwt.issue("plain_user", newPv))))
            .andExpect(status().isNotFound());
    }

    @Test
    void oldGrantStopsWorkingAfterEntranceDisabledAndReopened() throws Exception {
        String grant = enableEntrance("panel-7k2x");

        // 关闭入口
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete("/api/settings/entrance")
                .cookie(jwtCookie(jwt.issue("panel_admin"))))
            .andExpect(status().isOk());

        // 关闭后任何人都能直接访问登录页
        mvc.perform(get("/login")).andExpect(status().isOk());

        // 用同一个路径重新开启：旧许可不能再用
        var res = mvc.perform(post("/api/settings/entrance")
                .cookie(jwtCookie(jwt.issue("panel_admin")))
                .contentType("application/json")
                .content(mapper.writeValueAsString(java.util.Map.of("path", "panel-7k2x"))))
                .andExpect(status().isOk())
                .andReturn();
        assertFalse(res.getResponse().getCookie(SecurityEntranceService.COOKIE).getValue()
            .equals(grant), "重新开启入口后应下发新的许可");
        mvc.perform(get("/login")
                .cookie(new jakarta.servlet.http.Cookie(SecurityEntranceService.COOKIE, grant)))
            .andExpect(status().isNotFound());
    }

    @Test
    void onlyPersonalSettingsManagerCanManageEntranceAndTeamMemberCannot() throws Exception {
        mvc.perform(post("/api/settings/entrance")
                .cookie(jwtCookie(jwt.issue("plain_user")))
                .contentType("application/json")
                .content(mapper.writeValueAsString(java.util.Map.of("path", "panel-p7k2"))))
            .andExpect(status().isForbidden());

        // 团队版：普通成员不是平台管理员 → 403
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "enterprise");
        mvc.perform(post("/api/settings/entrance")
                .cookie(jwtCookie(jwt.issue("plain_user")))
                .contentType("application/json")
                .content(mapper.writeValueAsString(java.util.Map.of("path", "panel-q8m3"))))
            .andExpect(status().isForbidden());
    }

    @Test
    void publicConfigNeverLeaksEntrancePath() throws Exception {
        enableEntrance("panel-secret9");
        var res = mvc.perform(get("/api/settings/public"))
            .andExpect(status().isOk())
            .andReturn();
        String body = res.getResponse().getContentAsString();
        assertFalse(body.contains("panel-secret9"), "公开配置不能包含入口路径：" + body);
        assertFalse(body.contains(SecurityEntranceService.KEY_VERSION), "公开配置不能包含入口版本号");
    }

    @Test
    void cliResetRestoresEntranceWithoutHttpApi() throws Exception {
        // 启动参数恢复：不是 HTTP 接口，而是本机启动参数
        config.set(SecurityEntranceService.KEY_ENTRANCE, "panel-locked");
        entrances.restoreAtStartup("off");
        assertEquals("", config.get(SecurityEntranceService.KEY_ENTRANCE));
        String before = config.get(SecurityEntranceService.KEY_VERSION);
        entrances.restoreAtStartup("panel-restored");
        assertEquals("panel-restored", config.get(SecurityEntranceService.KEY_ENTRANCE));
        assertFalse(before.equals(config.get(SecurityEntranceService.KEY_VERSION)));
    }
}
