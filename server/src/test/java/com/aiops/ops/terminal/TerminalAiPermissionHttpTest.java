package com.aiops.ops.terminal;

import com.aiops.config.PlatformAccountService;
import com.aiops.config.SystemConfigService;
import com.aiops.mail.MailSender;
import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:terminal_ai_permission;MODE=MySQL;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TerminalAiPermissionHttpTest {
    @Autowired MockMvc mvc;
    @Autowired UserRepositories.UserRepo users;
    @Autowired SystemConfigService config;
    @Autowired SecurityService security;
    @MockitoBean MailSender mailSender;

    private SysUser user(String name, String role) {
        var user = new SysUser(); user.setUsername(name); user.setPassword("synthetic"); user.setRole(role);
        return users.saveAndFlush(user);
    }

    @Test void personalManagerCanSaveButOtherAccountOnlyReads() throws Exception {
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "personal");
        var manager = user("ai_manager", SysUser.ROLE_USER);
        user("ai_other", SysUser.ROLE_ADMIN);
        config.set(PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY, manager.getId().toString());
        String managerToken = "Bearer " + security.issue("ai_manager");
        String otherToken = "Bearer " + security.issue("ai_other");
        String body = "{\"enabled\":true,\"prefix\":\"#ai\",\"riskCommands\":[\"example-risk\"]}";
        mvc.perform(get("/api/terminal/ai").header("Authorization", otherToken)).andExpect(status().isOk());
        mvc.perform(post("/api/terminal/ai").header("Authorization", otherToken).contentType("application/json").content(body))
            .andExpect(status().isForbidden());
        mvc.perform(post("/api/terminal/ai").header("Authorization", managerToken).contentType("application/json").content(body))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.enabled").value(true))
            .andExpect(jsonPath("$.data.prefix").value("#ai"))
            .andExpect(jsonPath("$.data.riskCommands[0]").value("example-risk"));
        mvc.perform(get("/api/terminal/ai").header("Authorization", otherToken)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.enabled").value(true)).andExpect(jsonPath("$.data.canEdit").value(false));
        mvc.perform(get("/api/terminal/ai").header("Authorization", managerToken)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.canEdit").value(true));
        mvc.perform(post("/api/terminal/ai").header("Authorization", managerToken).contentType("application/json")
                .content("{\"enabled\":false,\"prefix\":\"@ai\",\"riskCommands\":[]}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.enabled").value(false))
            .andExpect(jsonPath("$.data.riskCommands[0]").value("rm"));
    }

    @Test void teamAdminCanSaveButOrdinaryAccountOnlyReads() throws Exception {
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "enterprise");
        user("ai_team_admin", SysUser.ROLE_ADMIN);
        user("ai_team_member", SysUser.ROLE_USER);
        String admin = "Bearer " + security.issue("ai_team_admin");
        String member = "Bearer " + security.issue("ai_team_member");
        String body = "{\"enabled\":true,\"prefix\":\"/ai\",\"riskCommands\":[\"example-team-risk\"]}";
        mvc.perform(get("/api/terminal/ai").header("Authorization", member)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.canEdit").value(false));
        mvc.perform(post("/api/terminal/ai").header("Authorization", member).contentType("application/json").content(body))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/terminal/ai").header("Authorization", admin)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.canEdit").value(true));
        mvc.perform(post("/api/terminal/ai").header("Authorization", admin).contentType("application/json").content(body))
            .andExpect(status().isOk());
    }
}
