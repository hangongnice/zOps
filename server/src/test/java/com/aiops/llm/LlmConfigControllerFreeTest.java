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

import java.time.LocalDate;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 平台免费模型的接口权限与状态回显：只有管理员能读写免费配置；
 * 普通用户能在 /api/llm/my 看到免费模型是否可用、自己的今日用量。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LlmConfigControllerFreeTest {

    private static final String FREE_KEY = "sk-free-test-key-123456";

    @Autowired MockMvc mvc;
    @Autowired UserRepositories.UserRepo userRepo;
    @Autowired UserRepositories.UsageRepo usageRepo;
    @Autowired SecurityService jwt;
    @Autowired SystemConfigService configService;

    private String userToken;
    private String adminToken;
    private Long userId;

    @BeforeEach
    void setup() {
        LlmUserContext.clear();
        usageRepo.deleteAll();
        userRepo.deleteAll();
        clearFreeConfig();

        saveUser("alice", SysUser.ROLE_USER);
        saveUser("root", SysUser.ROLE_ADMIN);
        userId = userRepo.findByUsername("alice").orElseThrow().getId();
        userToken = jwt.issue("alice", 0);
        adminToken = jwt.issue("root", 0);
    }

    @AfterEach
    void tearDown() {
        LlmUserContext.clear();
        usageRepo.deleteAll();
        userRepo.deleteAll();
        clearFreeConfig();
    }

    private void saveUser(String username, String role) {
        SysUser u = new SysUser();
        u.setUsername(username);
        u.setPassword("x");
        u.setNickname(username);
        u.setStatus(1);
        u.setRole(role);
        userRepo.save(u);
    }

    private void clearFreeConfig() {
        configService.set(FreeModelConfigService.KEY_ENABLED, "");
        configService.set(FreeModelConfigService.KEY_PROVIDER, "");
        configService.set(FreeModelConfigService.KEY_DAILY_REQUESTS, "");
        configService.set(FreeModelConfigService.KEY_DAILY_TOKENS, "");
        configService.set(FreeModelConfigService.KEY_RATE_PER_MINUTE, "");
        for (LlmConfigService.ProviderPreset p : LlmConfigService.ProviderPreset.ALL) {
            configService.set(FreeModelConfigService.modelKey(p.getId()), "");
            configService.set(FreeModelConfigService.baseKey(p.getId()), "");
            configService.set(FreeModelConfigService.keyKey(p.getId()), "");
            configService.set(FreeModelConfigService.ctxKey(p.getId()), "");
            configService.set(FreeModelConfigService.effortKey(p.getId()), "");
        }
    }

    private static String fullFreeBody() {
        return "{\"enabled\":true,\"provider\":\"deepseek\",\"model\":\"deepseek-chat\","
            + "\"apiKey\":\"" + FREE_KEY + "\",\"dailyRequests\":100,"
            + "\"dailyTokens\":100000,\"ratePerMinute\":10}";
    }

    private void saveFreeConfig() throws Exception {
        mvc.perform(post("/api/llm/free")
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content(fullFreeBody()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0));
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    @Test
    @DisplayName("普通用户不能读取或修改免费模型配置")
    void normalUser_cannotAccessFreeApis() throws Exception {
        mvc.perform(get("/api/llm/free")
                .header("Authorization", bearer(userToken)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403));

        mvc.perform(post("/api/llm/free")
                .header("Authorization", bearer(userToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content(fullFreeBody()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403));

        mvc.perform(post("/api/llm/free/clear-key")
                .header("Authorization", bearer(userToken)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @DisplayName("管理员保存并启用免费模型，返回配置与今日汇总结构")
    void admin_canSaveAndEnableFreeModel() throws Exception {
        mvc.perform(post("/api/llm/free")
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content(fullFreeBody()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.config.enabled").value(true))
            .andExpect(jsonPath("$.data.config.provider").value("deepseek"))
            .andExpect(jsonPath("$.data.config.model").value("deepseek-chat"))
            .andExpect(jsonPath("$.data.config.dailyRequests").value(100))
            .andExpect(jsonPath("$.data.config.dailyTokens").value(100000))
            .andExpect(jsonPath("$.data.config.ratePerMinute").value(10))
            .andExpect(jsonPath("$.data.today.requests").value(0))
            .andExpect(jsonPath("$.data.today.tokens").value(0))
            .andExpect(jsonPath("$.data.users").isArray());
    }

    @Test
    @DisplayName("管理员读取免费配置时 Key 只回显掩码，不含明文")
    void admin_getFree_returnsMaskedKeyAndTodayUsage() throws Exception {
        saveFreeConfig();

        mvc.perform(get("/api/llm/free")
                .header("Authorization", bearer(adminToken)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.config.maskedKey").value("sk-fre****3456"))
            .andExpect(jsonPath("$.data.config.maskedKey").value(not(FREE_KEY)))
            .andExpect(jsonPath("$.data.config.maskedKey").value(not(containsString(FREE_KEY))))
            .andExpect(jsonPath("$.data.providers.deepseek.model").value("deepseek-chat"))
            .andExpect(jsonPath("$.data.providers.deepseek.maskedKey").value("sk-fre****3456"))
            .andExpect(jsonPath("$.data.config.providers").doesNotExist())
            .andExpect(jsonPath("$.data.today.date").value(LocalDate.now().toString()))
            .andExpect(jsonPath("$.data.today.requests").value(0))
            .andExpect(jsonPath("$.data.today.tokens").value(0))
            .andExpect(jsonPath("$.data.today.users").value(0))
            .andExpect(jsonPath("$.data.users").isArray())
            .andExpect(jsonPath("$.data.users[0].id").value(userId))
            .andExpect(jsonPath("$.data.users[0].username").value("alice"))
            .andExpect(jsonPath("$.data.users[0].requests").value(0))
            .andExpect(jsonPath("$.data.users[0].tokens").value(0));
    }

    @Test
    @DisplayName("普通用户 /my 能看到免费模型状态与自己的今日用量")
    void normalUser_myShowsFreeModelStateAndTodayUsage() throws Exception {
        saveFreeConfig();

        UserLlmUsage usage = new UserLlmUsage();
        usage.setUserId(userId);
        usage.setUsageDate(LocalDate.now());
        usage.setRequests(3);
        usage.setTokens(1200L);
        usageRepo.save(usage);

        mvc.perform(get("/api/llm/my")
                .header("Authorization", bearer(userToken)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.freeModel.available").value(true))
            .andExpect(jsonPath("$.data.freeModel.usingFree").value(true))
            .andExpect(jsonPath("$.data.freeModel.dailyRequests").value(100))
            .andExpect(jsonPath("$.data.freeModel.dailyTokens").value(100000))
            .andExpect(jsonPath("$.data.freeModel.ratePerMinute").value(10))
            .andExpect(jsonPath("$.data.freeModel.todayRequests").value(3))
            .andExpect(jsonPath("$.data.freeModel.todayTokens").value(1200))
            .andExpect(jsonPath("$.data.maskedKey").value(""))
            .andExpect(jsonPath("$.data.webSearchMaskedKey").value(""))
            .andExpect(jsonPath("$.data.keySource").value("free"));
    }
}
