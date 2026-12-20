package com.aiops.memory;

import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
// Spring Boot 4 把 MockMvc 测试自动配置拆到了 spring-boot-webmvc-test，
// 包名从 org.springframework.boot.test.autoconfigure.web.servlet 迁到了 org.springframework.boot.webmvc.test.autoconfigure
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import jakarta.servlet.http.Cookie;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MemoryControllerTest {

    @Autowired MockMvc mvc;
    @Autowired FaultMemoryService service;
    @Autowired UserRepositories.UserRepo repo;
    @Autowired com.aiops.config.SystemConfigService config;
    private String previousMode;

    @BeforeEach
    void setup() {
        previousMode = config.deploymentMode();
        config.set(com.aiops.config.SystemConfigService.KEY_DEPLOYMENT_MODE, "personal");
        repo.deleteAll();
        SysUser u = new SysUser();
        u.setUsername("alice");
        u.setPassword(new BCryptPasswordEncoder().encode("secret123"));
        u.setNickname("爱丽丝");
        u.setStatus(1);
        repo.save(u);
    }

    @AfterEach
    void restoreMode() {
        config.set(com.aiops.config.SystemConfigService.KEY_DEPLOYMENT_MODE, previousMode);
    }

    /** 登录拿 HttpOnly cookie，后续请求带上它才是登录态。 */
    private Cookie login() throws Exception {
        var response = mvc.perform(post("/api/auth/login")
                .contentType("application/json")
                .content("{\"username\":\"alice\",\"password\":\"secret123\"}"))
            .andExpect(status().isOk())
            .andReturn().getResponse();
        String header = response.getHeader("Set-Cookie");
        if (header == null || !header.startsWith(AuthInterceptor.TOKEN_COOKIE + "=")) {
            throw new IllegalStateException("missing authentication cookie");
        }
        String value = header.substring(header.indexOf('=') + 1, header.indexOf(';'));
        return new Cookie(AuthInterceptor.TOKEN_COOKIE, value);
    }

    @Test
    void manualCreateIsEffectiveImmediately() throws Exception {
        mvc.perform(post("/api/memory/faults")
                .cookie(login())
                .contentType("application/json")
                .content("""
                    {"symptom":"手动录入的症状","rootCause":"手动录入的根因",
                     "fixCommand":"df -h","verifyCommand":"df -h"}"""))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void manualCreateRejectsBlankFields() throws Exception {
        mvc.perform(post("/api/memory/faults")
                .cookie(login())
                .contentType("application/json")
                .content("""
                    {"symptom":"  ","rootCause":"根因"}"""))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void updateRejectsOtherOwner() throws Exception {
        var bob = new SysUser();
        bob.setUsername("bob");
        bob.setPassword(new BCryptPasswordEncoder().encode("secret123"));
        bob.setNickname("鲍勃");
        bob.setStatus(1);
        repo.save(bob);

        FaultMemory m = service.remember(9L, 7L, "别人的经验", "根因", "cmd", "df -h", bob.getId())
            .orElseThrow();

        mvc.perform(put("/api/memory/faults/" + m.getId())
                .cookie(login())
                .contentType("application/json")
                .content("""
                    {"symptom":"改一下","rootCause":"改一下"}"""))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403));
    }
}
