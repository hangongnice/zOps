package com.aiops.auth;

import com.aiops.config.PlatformAccountService;
import com.aiops.config.SystemConfigService;
import com.aiops.user.SysUser;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
// Spring Boot 4 把 MockMvc 测试自动配置拆到了 spring-boot-webmvc-test，
// 包名从 org.springframework.boot.test.autoconfigure.web.servlet 迁到了 org.springframework.boot.webmvc.test.autoconfigure
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:auth_controller_contract;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "AIOPS_INITIAL_SETUP_TOKEN=" + AuthControllerTest.SETUP_TOKEN
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthControllerTest {
    static final String SETUP_TOKEN = "fixture-setup-token-0123456789abcdef";

    @Autowired MockMvc mvc;
    @Autowired UserRepositories.UserRepo repo;
    @Autowired SystemConfigService config;

    @BeforeEach
    void setup() {
        repo.deleteAll();
        SysUser u = new SysUser();
        u.setUsername("alice");
        u.setPassword(new BCryptPasswordEncoder().encode("secret123"));
        u.setNickname("爱丽丝");
        u.setStatus(1);
        repo.save(u);
    }

    /** Extract the HttpOnly cookie for protocol-level authentication tests. */
    private String loginAndGetToken() throws Exception {
        var response = mvc.perform(post("/api/auth/login")
                .contentType("application/json")
                .content("{\"username\":\"alice\",\"password\":\"secret123\"}"))
            .andExpect(status().isOk())
            .andReturn().getResponse();
        return tokenOfCookie(response.getHeader("Set-Cookie"));
    }

    private static String tokenOfCookie(String header) {
        if (header == null || !header.startsWith(AuthInterceptor.TOKEN_COOKIE + "=")) {
            throw new IllegalStateException("missing authentication cookie");
        }
        return header.substring(header.indexOf('=') + 1, header.indexOf(';'));
    }

    @Test
    void login_correctCredentials_returnsToken() throws Exception {
        mvc.perform(post("/api/auth/login")
                .contentType("application/json")
                .content("{\"username\":\"alice\",\"password\":\"secret123\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.message").value("ok"))
            .andExpect(jsonPath("$.data.token").doesNotExist())
            .andExpect(jsonPath("$.data.username").value("alice"))
            .andExpect(jsonPath("$.data.nickname").value("爱丽丝"))
            .andExpect(jsonPath("$.data.admin").value(false));
    }

    @Test
    void login_adminUser_returnsAdminTrue() throws Exception {
        SysUser admin = new SysUser();
        admin.setUsername("root");
        admin.setPassword(new BCryptPasswordEncoder().encode("secret123"));
        admin.setNickname("管理员");
        admin.setStatus(1);
        admin.setRole(SysUser.ROLE_ADMIN);
        repo.save(admin);

        mvc.perform(post("/api/auth/login")
                .contentType("application/json")
                .content("{\"username\":\"root\",\"password\":\"secret123\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.admin").value(true));
    }

    @Test
    void login_wrongPassword_returnsBusinessCode401() throws Exception {
        mvc.perform(post("/api/auth/login")
                .contentType("application/json")
                .content("{\"username\":\"alice\",\"password\":\"wrong-password\"}"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value(401))
            .andExpect(jsonPath("$.message").value("用户名或密码错误"));
    }

    @Test
    void login_blankUsername_returnsBusinessCode400() throws Exception {
        mvc.perform(post("/api/auth/login")
                .contentType("application/json")
                .content("{\"username\":\"\",\"password\":\"secret123\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void login_illegalUsernameChars_returnsBusinessCode400() throws Exception {
        mvc.perform(post("/api/auth/login")
                .contentType("application/json")
                .content("{\"username\":\"a b\\\"c\",\"password\":\"secret123\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void protectedEndpoint_withoutToken_returns401() throws Exception {
        // 认证失败返回 HTTP 401
        mvc.perform(get("/api/auth/me"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value(401))
            .andExpect(jsonPath("$.message").value("缺少 Authorization Bearer token"));
    }

    @Test
    void protectedEndpoint_withInvalidToken_returns401() throws Exception {
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer garbage.token.value"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value(401))
            .andExpect(jsonPath("$.message").value("token 无效或已过期"));
    }

    @Test
    void protectedEndpoint_withValidToken_returnsUsername() throws Exception {
        String token = loginAndGetToken();

        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.username").value("alice"));
    }

    @Test
    void explicitApiTokenEndpointCanBeRevoked() throws Exception {
        String body = mvc.perform(post("/api/auth/token").contentType("application/json")
                .content("{\"username\":\"alice\",\"password\":\"secret123\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.token").isNotEmpty())
            .andReturn().getResponse().getContentAsString();
        int start = body.indexOf("\"token\":\"") + 9;
        String token = body.substring(start, body.indexOf('"', start));
        mvc.perform(post("/api/auth/logout").header("Authorization", "Bearer " + token))
            .andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void logoutRevokesOnlyTheCurrentCookieEvenWhenReplayedAsBearer() throws Exception {
        String first = loginAndGetToken();
        String second = loginAndGetToken();
        assertTrue(!first.equals(second), "same-second logins must have independent tokens");
        mvc.perform(post("/api/auth/logout").cookie(new Cookie(AuthInterceptor.TOKEN_COOKIE, first)))
            .andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + first))
            .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").cookie(new Cookie(AuthInterceptor.TOKEN_COOKIE, second)))
            .andExpect(status().isOk());
    }

    @Test
    void ping_isPublic_noTokenNeeded() throws Exception {
        mvc.perform(get("/api/ping"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("ok"));
    }

    @Test
    void login_isPublic_noTokenNeeded() throws Exception {
        mvc.perform(post("/api/auth/login")
                .contentType("application/json")
                .content("{\"username\":\"alice\",\"password\":\"secret123\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void initialRegistration_withSetupToken_doesNotRequireLogin() throws Exception {
        repo.deleteAll();
        var original = Map.of(
            SystemConfigService.KEY_REGISTRATION_ENABLED, config.get(SystemConfigService.KEY_REGISTRATION_ENABLED),
            SystemConfigService.KEY_DEPLOYMENT_MODE, config.get(SystemConfigService.KEY_DEPLOYMENT_MODE),
            PlatformAccountService.INITIAL_SETUP_COMPLETED, config.get(PlatformAccountService.INITIAL_SETUP_COMPLETED),
            PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY, config.get(PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY),
            PlatformAccountService.OWNER_KEY, config.get(PlatformAccountService.OWNER_KEY));
        try {
            config.setAll(Map.of(
                SystemConfigService.KEY_REGISTRATION_ENABLED, "false",
                PlatformAccountService.INITIAL_SETUP_COMPLETED, "false"));
            var response = mvc.perform(post("/api/auth/register")
                    .header("X-Forwarded-For", "203.0.113.50")
                    .contentType("application/json")
                    .content("""
                        {"username":"newuser","password":"secret123","nickname":"新用户",
                         "email":"newuser@example.test","deploymentMode":"personal","setupToken":"%s"}
                        """.formatted(SETUP_TOKEN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.token").doesNotExist())
                .andExpect(jsonPath("$.data.username").value("newuser"))
                .andExpect(jsonPath("$.data.nickname").value("新用户"))
                .andReturn().getResponse();

            mvc.perform(get("/api/auth/me").cookie(new Cookie(AuthInterceptor.TOKEN_COOKIE,
                    tokenOfCookie(response.getHeader("Set-Cookie")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value("newuser"));
        } finally {
            config.setAll(original);
        }
    }

    @Test
    void initialRegistration_withoutSetupToken_isForbidden() throws Exception {
        repo.deleteAll();
        String original = config.get(PlatformAccountService.INITIAL_SETUP_COMPLETED);
        config.set(PlatformAccountService.INITIAL_SETUP_COMPLETED, "false");
        try {
            mvc.perform(post("/api/auth/register")
                    .contentType("application/json")
                    .content("""
                        {"username":"newuser","password":"secret123","nickname":"新用户",
                         "email":"newuser@example.test","deploymentMode":"personal"}
                        """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403))
                .andExpect(jsonPath("$.message").value("初始化凭据不正确"));
            assertEquals(0, repo.count());
        } finally {
            config.set(PlatformAccountService.INITIAL_SETUP_COMPLETED, original);
        }
    }

    @Test
    void register_switchOff_returnsBusinessCode403() throws Exception {
        String original = config.get(SystemConfigService.KEY_REGISTRATION_ENABLED);
        config.set(SystemConfigService.KEY_REGISTRATION_ENABLED, "false");
        try {
            mvc.perform(post("/api/auth/register")
                    .contentType("application/json")
                    .content("{\"username\":\"closeduser\",\"password\":\"secret123\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403));
            assertTrue(repo.findByUsername("closeduser").isEmpty());
        } finally {
            config.set(SystemConfigService.KEY_REGISTRATION_ENABLED, original);
        }
    }
}
