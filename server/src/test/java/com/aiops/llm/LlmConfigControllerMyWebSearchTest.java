package com.aiops.llm;

import com.aiops.config.SystemConfigService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 普通用户自己的联网检索开关与 DeepSeek 搜索 Key：
 * 个人开关必须同时满足「管理员总闸开启 + 自己填过 DeepSeek Key」才真正生效。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LlmConfigControllerMyWebSearchTest {

    private static final String SEARCH_KEY = "sk-alice-deepseek-search-123456";

    @Autowired MockMvc mvc;
    @Autowired UserRepositories.UserRepo repo;
    @Autowired SecurityService jwt;
    @Autowired SystemConfigService configService;
    @Autowired LlmConfigService service;

    private String aliceToken;
    private String adminToken;
    private Long aliceId;

    @BeforeEach
    void setup() {
        LlmUserContext.clear();
        configService.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "enterprise");
        repo.deleteAll();
        for (LlmConfigService.ProviderPreset p : LlmConfigService.ProviderPreset.ALL) {
            configService.set(LlmConfigService.modelKey(p.getId()), "");
            configService.set(LlmConfigService.keyKey(p.getId()), "");
            configService.set(LlmConfigService.baseKey(p.getId()), "");
            configService.set(LlmConfigService.ctxKey(p.getId()), "");
            configService.set(LlmConfigService.effortKey(p.getId()), "");
        }
        configService.set(LlmConfigService.KEY_PROVIDER, "");
        configService.set(LlmConfigService.KEY_MODEL, "");
        configService.set(LlmConfigService.KEY_API_KEY_ENC, "");
        configService.set(LlmConfigService.KEY_CUSTOM_BASE_URL, "");
        configService.set(LlmConfigService.KEY_WEB_SEARCH, "");

        SysUser alice = saveUser("alice", SysUser.ROLE_USER);
        saveUser("root", SysUser.ROLE_ADMIN);
        aliceId = alice.getId();
        aliceToken = jwt.issue("alice", 0);
        adminToken = jwt.issue("root", 0);
    }

    @AfterEach
    void clearContext() {
        LlmUserContext.clear();
        configService.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "enterprise");
    }

    @Test
    void personalEditionUsesOwnKeyAndPreferenceWithoutTeamMasterSwitch() throws Exception {
        configService.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "personal");
        saveSearchKey();
        mvc.perform(post("/api/llm/my/web-search").header("Authorization", bearer(aliceToken))
            .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.webSearchMasterEnabled").value(true))
            .andExpect(jsonPath("$.data.webSearchEnabled").value(true));
        assertFalse(service.webSearchRawEnabled(), "个人版不能替团队版打开全局总开关");
        LlmUserContext.set(aliceId);
        assertTrue(service.webSearchEnabled());
    }

    private SysUser saveUser(String username, String role) {
        SysUser u = new SysUser();
        u.setUsername(username);
        u.setPassword("x");
        u.setNickname(username);
        u.setStatus(1);
        u.setRole(role);
        return repo.save(u);
    }

    private String bearer(String token) {
        return "Bearer " + token;
    }

    private void saveSearchKey() throws Exception {
        mvc.perform(post("/api/llm/my/web-search/key")
                .header("Authorization", bearer(aliceToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"apiKey\":\"" + SEARCH_KEY + "\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    @DisplayName("普通用户没有自己的 DeepSeek Key 时不能开启联网检索")
    void cannotEnableWithoutOwnDeepSeekKey() throws Exception {
        mvc.perform(post("/api/llm/my/web-search")
                .header("Authorization", bearer(aliceToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @DisplayName("保存搜索 Key 后加密入库，再开启成功")
    void saveKeyThenEnable() throws Exception {
        configService.set(LlmConfigService.KEY_WEB_SEARCH, "true");

        saveSearchKey();

        String stored = configService.get(LlmConfigService.userSearchKey(
            aliceId, LlmConfigService.ProviderPreset.DEEPSEEK_ID));
        assertFalse(stored.isBlank(), "库里应有用户自己的搜索 Key");
        assertNotEquals(SEARCH_KEY, stored, "库里不能存明文 Key");
        assertFalse(stored.contains(SEARCH_KEY), "密文里不能包含明文");

        mvc.perform(post("/api/llm/my/web-search")
                .header("Authorization", bearer(aliceToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.webSearchSupported").value(true))
            .andExpect(jsonPath("$.data.webSearchMasterEnabled").value(true))
            .andExpect(jsonPath("$.data.webSearchEnabled").value(true));
    }

    @Test
    @DisplayName("管理员总闸关闭时，个人开关为开也不生效")
    void masterSwitchOff_overridesPersonalOn() throws Exception {
        saveSearchKey();
        mvc.perform(post("/api/llm/my/web-search")
                .header("Authorization", bearer(aliceToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true}"))
            .andExpect(jsonPath("$.code").value(0));

        mvc.perform(get("/api/llm/my")
                .header("Authorization", bearer(aliceToken)))
            .andExpect(jsonPath("$.data.webSearchMasterEnabled").value(false))
            .andExpect(jsonPath("$.data.webSearchEnabled").value(false));

        LlmUserContext.set(aliceId);
        assertFalse(service.webSearchEnabled(), "总闸关闭时个人开关不能生效");
    }

    @Test
    @DisplayName("管理员总闸与个人开关都开时才生效")
    void masterAndPersonalBothOn_takesEffect() throws Exception {
        configService.set(LlmConfigService.KEY_WEB_SEARCH, "true");
        saveSearchKey();
        mvc.perform(post("/api/llm/my/web-search")
                .header("Authorization", bearer(aliceToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true}"))
            .andExpect(jsonPath("$.code").value(0));

        LlmUserContext.set(aliceId);
        assertTrue(service.webSearchEnabled(), "总闸与个人开关都开时应生效");
    }

    @Test
    @DisplayName("普通用户不能调用管理员的全局联网检索接口")
    void normalUser_cannotUseGlobalWebSearchEndpoints() throws Exception {
        mvc.perform(post("/api/llm/web-search")
                .header("Authorization", bearer(aliceToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403));

        mvc.perform(post("/api/llm/web-search/key")
                .header("Authorization", bearer(aliceToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"apiKey\":\"" + SEARCH_KEY + "\"}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403));
    }

    @Autowired com.aiops.team.TeamRepository teams;
    @Autowired com.aiops.team.TeamMemberRepository teamMembers;
    @Autowired com.aiops.repo.HostRepositories.HostRepo hosts;

    @Test
    void teamLeaderAndAdminControlSearchWithoutLeakingToOtherTeams() throws Exception {
        var team = new com.aiops.team.Team();
        team.setOwnerId(aliceId);
        team.setName("search-test-" + System.nanoTime());
        long id = teams.saveAndFlush(team).getId();
        var member = new com.aiops.team.TeamMember();
        member.setTeamId(id);
        member.setUserId(aliceId);
        member.setRole(com.aiops.team.TeamRole.OPERATOR);
        teamMembers.saveAndFlush(member);
        var host = new com.aiops.host.Host();
        host.setTeamId(id);
        host.setName("search-host");
        host.setHost("search-fixture.invalid");
        host.setUsername("fixture");
        host.setPasswordEnc("test-only");
        hosts.saveAndFlush(host);
        try {
            String rule = "{\"teamId\":" + id + ",\"mode\":\"ENABLED\"}";
            mvc.perform(post("/api/llm/my/web-search/team").header("Authorization", bearer(aliceToken))
                    .contentType(MediaType.APPLICATION_JSON).content(rule)).andExpect(status().isForbidden());
            member.setRole(com.aiops.team.TeamRole.ADMIN);
            teamMembers.saveAndFlush(member);
            mvc.perform(post("/api/llm/my/web-search/team").header("Authorization", bearer(aliceToken))
                    .contentType(MediaType.APPLICATION_JSON).content(rule)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.webSearchTeams['" + id + "'].allowed").value(true))
                    .andExpect(jsonPath("$.data.webSearchTeams['" + id + "'].canManage").value(true));
            assertFalse(service.webSearchRawEnabled());
            saveSearchKey();
            service.setWebSearchEnabledForUser(aliceId, true, "alice");
            LlmUserContext.set(aliceId);
            assertTrue(service.webSearchEnabledForTargets(host.getId(), null));
            assertFalse(service.webSearchEnabledForTargets(null, null));
            assertFalse(service.webSearchEnabledForTargets(null, java.util.Set.of(host.getId(), 999999991L)));
            LlmUserContext.clear();
            member.setRole(com.aiops.team.TeamRole.READONLY);
            teamMembers.saveAndFlush(member);
            mvc.perform(post("/api/llm/my/web-search/team").header("Authorization", bearer(aliceToken))
                    .contentType(MediaType.APPLICATION_JSON).content(rule)).andExpect(status().isForbidden());
            mvc.perform(post("/api/llm/my/web-search/team").header("Authorization", bearer(adminToken))
                    .contentType(MediaType.APPLICATION_JSON).content(rule.replace("ENABLED","DISABLED")))
                    .andExpect(status().isOk());
            service.setWebSearchEnabled(true);
            LlmUserContext.set(aliceId);
            assertFalse(service.webSearchEnabledForTargets(host.getId(), null));
            LlmUserContext.clear();
            service.setWebSearchEnabled(false);
            mvc.perform(post("/api/llm/my/web-search/team").header("Authorization", bearer(adminToken))
                    .contentType(MediaType.APPLICATION_JSON).content(rule)).andExpect(status().isForbidden());
            mvc.perform(post("/api/llm/web-search/delegate").header("Authorization", bearer(aliceToken)))
                    .andExpect(status().isForbidden());
            mvc.perform(post("/api/llm/web-search/delegate").header("Authorization", bearer(adminToken)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.webSearchPlatformMode").value("TEAMS"));
        } finally {
            LlmUserContext.clear();
            hosts.deleteById(host.getId());
            teamMembers.deleteById(member.getId());
            teams.deleteById(id);
            configService.set("llm.team." + id + ".web_search", "");
        }
    }
}
