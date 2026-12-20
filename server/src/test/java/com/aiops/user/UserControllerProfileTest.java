package com.aiops.user;

import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 「修改自己的昵称」接口的 HTTP 层测试。 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UserControllerProfileTest {

    @Autowired MockMvc mvc;
    @Autowired UserRepositories.UserRepo repo;
    @Autowired SecurityService jwt;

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

    @Test
    void updateOwnProfile_changesNickname() throws Exception {
        String token = jwt.issue("alice", 0);

        mvc.perform(put("/api/users/me")
                .header("Authorization", "Bearer " + token)
                .contentType("application/json")
                .content("{\"nickname\":\"新昵称\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.nickname").value("新昵称"));

        assertEquals("新昵称", repo.findByUsername("alice").orElseThrow().getNickname());
    }

    @Test
    void updateOwnProfile_blankNickname_returnsBusinessCode400() throws Exception {
        String token = jwt.issue("alice", 0);

        mvc.perform(put("/api/users/me")
                .header("Authorization", "Bearer " + token)
                .contentType("application/json")
                .content("{\"nickname\":\"\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void updateOwnProfile_withoutToken_returns401() throws Exception {
        mvc.perform(put("/api/users/me")
                .contentType("application/json")
                .content("{\"nickname\":\"新昵称\"}"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void changeEmail_updatesOnlyCurrentAccountAndReturnsEmail() throws Exception {
        SysUser other = new SysUser();
        other.setUsername("other");
        other.setPassword("unused");
        other.setEmail("other@example.com");
        repo.save(other);
        mvc.perform(put("/api/users/me/email")
                .header("Authorization", "Bearer " + jwt.issue("alice", 0))
                .contentType("application/json")
                .content("{\"email\":\" alice@example.com \",\"password\":\"secret123\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.email").value("alice@example.com"));
        mvc.perform(get("/api/users/me")
                .header("Authorization", "Bearer " + jwt.issue("alice", 0)))
            .andExpect(jsonPath("$.data.email").value("alice@example.com"));
        assertEquals("other@example.com", repo.findByUsername("other").orElseThrow().getEmail());
    }

    @Test
    void changeEmail_rejectsWrongPasswordAndLeavesEmailUnchanged() throws Exception {
        mvc.perform(put("/api/users/me/email")
                .header("Authorization", "Bearer " + jwt.issue("alice", 0))
                .contentType("application/json")
                .content("{\"email\":\"new@example.com\",\"password\":\"wrong\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message").value("当前密码不正确"));
        assertEquals(null, repo.findByUsername("alice").orElseThrow().getEmail());
    }

    @Test
    void changeEmail_rejectsDuplicateAndInvalidAddress() throws Exception {
        SysUser other = new SysUser();
        other.setUsername("other");
        other.setPassword("unused");
        other.setEmail("taken@example.com");
        repo.save(other);
        mvc.perform(put("/api/users/me/email")
                .header("Authorization", "Bearer " + jwt.issue("alice", 0))
                .contentType("application/json")
                .content("{\"email\":\"TAKEN@example.com\",\"password\":\"secret123\"}"))
            .andExpect(status().isConflict());
        mvc.perform(put("/api/users/me/email")
                .header("Authorization", "Bearer " + jwt.issue("alice", 0))
                .contentType("application/json")
                .content("{\"email\":\"invalid\",\"password\":\"secret123\"}"))
            .andExpect(status().isBadRequest());
        assertEquals(null, repo.findByUsername("alice").orElseThrow().getEmail());
    }

    @Test
    void changeEmail_withoutTokenReturns401() throws Exception {
        mvc.perform(put("/api/users/me/email")
                .contentType("application/json")
                .content("{\"email\":\"new@example.com\",\"password\":\"secret123\"}"))
            .andExpect(status().isUnauthorized());
    }
}
