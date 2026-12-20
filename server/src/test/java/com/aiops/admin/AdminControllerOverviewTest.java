package com.aiops.admin;

import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AdminControllerOverviewTest {

    @Autowired MockMvc mvc;
    @Autowired UserRepositories.UserRepo repo;
    @Autowired SecurityService security;

    @BeforeEach
    void setup() {
        repo.deleteAll();
        repo.save(user("admin", SysUser.ROLE_ADMIN));
        repo.save(user("bob", SysUser.ROLE_USER));
    }

    private static SysUser user(String name, String role) {
        SysUser u = new SysUser();
        u.setUsername(name);
        u.setPassword(new BCryptPasswordEncoder().encode("secret123"));
        u.setNickname(name);
        u.setStatus(1);
        u.setRole(role);
        return u;
    }

    @Test
    void admin_getsOverview() throws Exception {
        mvc.perform(get("/api/admin/overview")
                .header("Authorization", "Bearer " + security.issue("admin", 0)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.totals.userCount").value(2))
            .andExpect(jsonPath("$.data.totals.enabledUserCount").value(2))
            .andExpect(jsonPath("$.data.totals.hostCount").isNumber())
            .andExpect(jsonPath("$.data.totals.sessionCount").isNumber())
            .andExpect(jsonPath("$.data.totals.roundCount").isNumber())
            .andExpect(jsonPath("$.data.totals.commandCount").isNumber())
            .andExpect(jsonPath("$.data.totals.deniedCommandCount").isNumber())
            .andExpect(jsonPath("$.data.totals.activeToday").isNumber())
            .andExpect(jsonPath("$.data.users").isArray());
    }

    @Test
    void normalUser_isRejectedWith403Code() throws Exception {
        mvc.perform(get("/api/admin/overview")
                .header("Authorization", "Bearer " + security.issue("bob", 0)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403))
            .andExpect(jsonPath("$.message").value("只有管理员可以查看平台使用总览"));
    }

    @Test
    void withoutToken_returnsHttp401() throws Exception {
        mvc.perform(get("/api/admin/overview"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value(401));
    }
}
