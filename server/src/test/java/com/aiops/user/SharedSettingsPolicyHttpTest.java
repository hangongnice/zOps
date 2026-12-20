package com.aiops.user;

import com.aiops.config.PlatformAccountService;
import com.aiops.config.SystemConfigService;
import com.aiops.mail.MailSender;
import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:shared_policy_http;MODE=MySQL;DB_CLOSE_DELAY=-1", "AIOPS_PERSONAL_SETTINGS_MANAGER=bob"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SharedSettingsPolicyHttpTest {
    @Autowired MockMvc mvc;
    @Autowired UserRepositories.UserRepo users;
    @Autowired NoticeRepositories.SysConfigRepo settings;
    @Autowired SystemConfigService config;
    @Autowired IdentityPolicy identity;
    @Autowired SecurityService security;
    @MockitoBean MailSender mailSender;

    private SysUser user(String name, String role) {
        var user = new SysUser(); user.setUsername(name); user.setPassword("synthetic"); user.setRole(role);
        return users.saveAndFlush(user);
    }

    @Test void recordedManagerSurvivesPolicyRecreationAndCannotBeOverriddenOrTransferred() throws Exception {
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "personal");
        SysUser alice = user("alice", SysUser.ROLE_USER);
        SysUser bob = user("bob", SysUser.ROLE_ADMIN);
        config.set(PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY, alice.getId().toString());
        String a = "Bearer " + security.issue("alice");
        String b = "Bearer " + security.issue("bob");
        mvc.perform(get("/api/settings/my").header("Authorization", a)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.canWriteSharedSettings").value(true));
        mvc.perform(get("/api/settings/my").header("Authorization", b)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.canWriteSharedSettings").value(false));
        mvc.perform(get("/api/settings").header("Authorization", a)).andExpect(status().isOk());
        mvc.perform(get("/api/settings").header("Authorization", b)).andExpect(status().isForbidden());
        mvc.perform(post("/api/settings").header("Authorization", a).contentType("application/json").content("{\"guardDeny\":\"blocked-example\"}"))
            .andExpect(status().isOk());
        mvc.perform(post("/api/settings").header("Authorization", b).contentType("application/json").content("{\"guardDeny\":\"other\"}"))
            .andExpect(status().isForbidden());
        mvc.perform(post("/api/mail/config").header("Authorization", b).contentType("application/json").content("{\"smtpHost\":\"smtp.example.test\"}"))
            .andExpect(status().isForbidden());
        mvc.perform(post("/api/mail/my").header("Authorization", b).contentType("application/json").content("{\"address\":\"bob@example.test\"}"))
            .andExpect(status().isOk());
        alice.setStatus(0); users.saveAndFlush(alice);
        var recreated = new SharedSettingsPolicy(identity, users, settings, "bob");
        assertFalse(recreated.canWrite(bob), "记录仍是 Alice，环境变量不能接管");
        mvc.perform(post("/api/settings").header("Authorization", b).contentType("application/json").content("{\"approvalMode\":\"plan\"}"))
            .andExpect(status().isForbidden());
    }
}
