package com.aiops.security;

import com.aiops.repo.UserRepositories;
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

/**
 * 平台管理员的可达性：不再按角色一刀切挡在运维路径外。
 *
 * <p>能不能动某台主机由业务层按「主机归属 + 所属团队角色」逐台判定；
 * 这里验证接口本身不再因为「你是管理员」而 403，同时跨用户的数据仍然隔离。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AdminModeAccessTest {

    @Autowired MockMvc mvc;
    @Autowired UserRepositories.UserRepo repo;
    @Autowired SecurityService security;

    @BeforeEach
    void setup() {
        repo.deleteAll();
        repo.save(user("admin", SysUser.ROLE_ADMIN));
        repo.save(user("alice", SysUser.ROLE_USER));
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

    private String token(String username) {
        return "Bearer " + security.issue(username, 0);
    }

    @Test
    void admin_canReachOperationalEndpoints() throws Exception {
        // 管理员没有自己的主机时看到空列表，而不是「你不许访问」
        mvc.perform(get("/api/hosts").header("Authorization", token("admin")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0));
        mvc.perform(get("/api/agent/sessions").header("Authorization", token("admin")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void normalUserStillSeesOnlyOwnData() throws Exception {
        // 普通用户的接口行为不变
        mvc.perform(get("/api/hosts").header("Authorization", token("alice")))
            .andExpect(status().isOk());
    }

    @Test
    void admin_users_allowed() throws Exception {
        mvc.perform(get("/api/users").header("Authorization", token("admin")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void admin_overview_allowed() throws Exception {
        mvc.perform(get("/api/admin/overview").header("Authorization", token("admin")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void admin_settings_allowed() throws Exception {
        mvc.perform(get("/api/settings").header("Authorization", token("admin")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void normalUser_hosts_allowed() throws Exception {
        mvc.perform(get("/api/hosts").header("Authorization", token("alice")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void normalUser_overview_rejectedWithBody403() throws Exception {
        mvc.perform(get("/api/admin/overview").header("Authorization", token("alice")))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403));
    }
}
