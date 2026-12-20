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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 「模型设置 → 配置管理」按厂商清空：只动指定厂商，绝不顺手清掉其它厂商；
 * 缺少或写错 provider 都必须 400，而不是退化成「清空全部」。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LlmConfigControllerMyResetTest {

    @Autowired MockMvc mvc;
    @Autowired UserRepositories.UserRepo userRepo;
    @Autowired SecurityService jwt;
    @Autowired SystemConfigService configService;

    private String userToken;
    private Long userId;

    @BeforeEach
    void setup() {
        LlmUserContext.clear();
        userRepo.deleteAll();
        clearFreeConfig();

        SysUser u = new SysUser();
        u.setUsername("alice");
        u.setPassword("x");
        u.setNickname("alice");
        u.setStatus(1);
        u.setRole(SysUser.ROLE_USER);
        userRepo.save(u);
        userId = userRepo.findByUsername("alice").orElseThrow().getId();
        userToken = jwt.issue("alice", 0);
        clearUserConfig();
    }

    @AfterEach
    void tearDown() {
        LlmUserContext.clear();
        userRepo.deleteAll();
        clearFreeConfig();
        clearUserConfig();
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
        }
    }

    private void clearUserConfig() {
        if (userId == null) {
            return;
        }
        configService.set(LlmConfigService.userKey(userId, LlmConfigService.KEY_PROVIDER), "");
        for (LlmConfigService.ProviderPreset p : LlmConfigService.ProviderPreset.ALL) {
            configService.set(LlmConfigService.userKey(userId, LlmConfigService.modelKey(p.getId())), "");
            configService.set(LlmConfigService.userKey(userId, LlmConfigService.keyKey(p.getId())), "");
            configService.set(LlmConfigService.userKey(userId, LlmConfigService.baseKey(p.getId())), "");
            configService.set(LlmConfigService.userKey(userId, LlmConfigService.ctxKey(p.getId())), "");
            configService.set(LlmConfigService.userKey(userId, LlmConfigService.effortKey(p.getId())), "");
        }
    }

    private void saveMy(String provider, String model, String apiKey) throws Exception {
        mvc.perform(post("/api/llm/my")
                .header("Authorization", "Bearer " + userToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"provider\":\"" + provider + "\",\"model\":\"" + model
                    + "\",\"apiKey\":\"" + apiKey + "\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    @DisplayName("只清 MiniMax：DeepSeek 的 Key / 模型与当前厂商都不变")
    void resetProvider_clearsOnlyTarget() throws Exception {
        saveMy("minimax", "mini-model", "sk-mini-key-123456");
        saveMy("deepseek", "deepseek-chat", "sk-ds-key-123456");

        mvc.perform(post("/api/llm/my/reset-provider")
                .param("provider", "minimax")
                .header("Authorization", "Bearer " + userToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.provider").value("deepseek"))
            .andExpect(jsonPath("$.data.savedByUser.provider").value("deepseek"))
            .andExpect(jsonPath("$.data.savedByUser.saved.minimax.hasKey").value(false))
            .andExpect(jsonPath("$.data.savedByUser.saved.minimax.model").value(""))
            .andExpect(jsonPath("$.data.savedByUser.saved.deepseek.hasKey").value(true))
            .andExpect(jsonPath("$.data.savedByUser.saved.deepseek.model").value("deepseek-chat"))
            .andExpect(jsonPath("$.data.userConfigured").value(true));
    }

    @Test
    @DisplayName("清当前厂商后退回部署默认厂商，其它厂商的 Key 保留")
    void resetProvider_clearsActive_andFallsBack() throws Exception {
        saveMy("deepseek", "deepseek-chat", "sk-ds-key-123456");
        saveMy("minimax", "mini-model", "sk-mini-key-123456");

        mvc.perform(post("/api/llm/my/reset-provider")
                .param("provider", "minimax")
                .header("Authorization", "Bearer " + userToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.savedByUser.provider").value(""))
            .andExpect(jsonPath("$.data.savedByUser.saved.minimax.hasKey").value(false))
            .andExpect(jsonPath("$.data.savedByUser.saved.deepseek.hasKey").value(true))
            .andExpect(jsonPath("$.data.userConfigured").value(true));
    }

    @Test
    @DisplayName("缺少 provider 回 400，配置原样保留")
    void resetProvider_missingProvider_isRejected() throws Exception {
        saveMy("minimax", "mini-model", "sk-mini-key-123456");

        mvc.perform(post("/api/llm/my/reset-provider")
                .header("Authorization", "Bearer " + userToken))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        mvc.perform(post("/api/llm/my/reset-provider")
                .param("provider", "")
                .header("Authorization", "Bearer " + userToken))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));

        mvc.perform(get("/api/llm/my").header("Authorization", "Bearer " + userToken))
            .andExpect(jsonPath("$.data.savedByUser.saved.minimax.hasKey").value(true))
            .andExpect(jsonPath("$.data.savedByUser.saved.minimax.model").value("mini-model"));
    }

    @Test
    @DisplayName("未知厂商回 400，且不会清空任何厂商")
    void resetProvider_unknownProvider_isRejected() throws Exception {
        saveMy("minimax", "mini-model", "sk-mini-key-123456");

        mvc.perform(post("/api/llm/my/reset-provider")
                .param("provider", "no-such-provider")
                .header("Authorization", "Bearer " + userToken))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400))
            .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("厂商")));

        mvc.perform(get("/api/llm/my").header("Authorization", "Bearer " + userToken))
            .andExpect(jsonPath("$.data.savedByUser.saved.minimax.hasKey").value(true))
            .andExpect(jsonPath("$.data.userConfigured").value(true));
    }

    @Test
    @DisplayName("未登录不能按厂商清空")
    void resetProvider_requiresLogin() throws Exception {
        mvc.perform(post("/api/llm/my/reset-provider").param("provider", "minimax"))
            .andExpect(status().isUnauthorized());
    }
}
