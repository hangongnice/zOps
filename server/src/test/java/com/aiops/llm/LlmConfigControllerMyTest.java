package com.aiops.llm;

import com.aiops.config.SystemConfigService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 「我的 AI 模型」接口：普通用户可读写自己的配置，互不影响；
 * 任何用户都不能借用别人的全局 Key；全局配置的写接口仍然只对管理员开放。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LlmConfigControllerMyTest {

    private static final String ALICE_KEY = "sk-alice-key-123456789";
    private static final String BOB_KEY = "sk-bob-key-987654321";
    private static final String GLOBAL_KEY = "sk-global-key-123456";

    @Autowired MockMvc mvc;
    @Autowired UserRepositories.UserRepo repo;
    @Autowired SecurityService jwt;
    @Autowired SystemConfigService configService;

    private String aliceToken;
    private String bobToken;
    private String adminToken;

    @BeforeEach
    void setup() {
        LlmUserContext.clear();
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

        saveUser("alice", SysUser.ROLE_USER);
        saveUser("bob", SysUser.ROLE_USER);
        saveUser("root", SysUser.ROLE_ADMIN);
        aliceToken = jwt.issue("alice", 0);
        bobToken = jwt.issue("bob", 0);
        adminToken = jwt.issue("root", 0);
    }

    private void saveUser(String username, String role) {
        SysUser u = new SysUser();
        u.setUsername(username);
        u.setPassword("x");
        u.setNickname(username);
        u.setStatus(1);
        u.setRole(role);
        repo.save(u);
    }

    private void saveGlobal(String provider, String model, String key) {
        configService.set(LlmConfigService.KEY_PROVIDER, provider);
        configService.set(LlmConfigService.modelKey(provider), model);
        configService.set(LlmConfigService.keyKey(provider), jwt.encrypt(key));
    }

    private String bearer(String token) {
        return "Bearer " + token;
    }

    @Autowired LlmConfigService configs;

    @Test
    void previewUsesDraftWithoutChangingSavedKey() {
        var alice = repo.findByUsername("alice").orElseThrow().getId();
        String url = "https://example.com/v1";
        configs.updateForUser(alice, new LlmConfigService.UpdateRequest("custom", null, ALICE_KEY, url, null, null), "alice");
        var draft = new LlmConfigService.UpdateRequest("custom", null, BOB_KEY, url, null, null);
        var saved = new LlmConfigService.UpdateRequest("custom", null, null, url, null, null);
        var changed = new LlmConfigService.UpdateRequest("custom", null, null, "https://other.example.com/v1", null, null);
        org.junit.jupiter.api.Assertions.assertEquals(BOB_KEY, configs.modelListTarget(alice, draft).apiKey());
        org.junit.jupiter.api.Assertions.assertEquals(ALICE_KEY, configs.modelListTarget(alice, saved).apiKey());
        org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class, () -> configs.modelListTarget(alice, changed));
    }

    @Test
    void previewRejectsMissingPersonalKeyEvenWithGlobalKey() throws Exception {
        saveGlobal("deepseek", "demo", GLOBAL_KEY);
        mvc.perform(post("/api/llm/my/models")
                .header("Authorization", bearer(aliceToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"provider\":\"deepseek\"}"))
            .andExpect(jsonPath("$.code").value(400));
        org.junit.jupiter.api.Assertions.assertNull(LlmTargetContext.current());
    }

    @Test
    @DisplayName("普通用户可以保存自己的配置，并能读回")
    void normalUser_canSaveAndReadOwnConfig() throws Exception {
        mvc.perform(post("/api/llm/my")
                .header("Authorization", bearer(aliceToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"provider\":\"deepseek\",\"model\":\"alice-model\","
                    + "\"apiKey\":\"" + ALICE_KEY + "\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.provider").value("deepseek"))
            .andExpect(jsonPath("$.data.model").value("alice-model"))
            .andExpect(jsonPath("$.data.hasKey").value(true));

        mvc.perform(get("/api/llm/my")
                .header("Authorization", bearer(aliceToken)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.provider").value("deepseek"))
            .andExpect(jsonPath("$.data.model").value("alice-model"))
            .andExpect(jsonPath("$.data.hasKey").value(true))
            .andExpect(jsonPath("$.data.maskedKey").value("sk-ali****6789"))
            .andExpect(jsonPath("$.data.saved.deepseek.hasKey").value(true))
            .andExpect(jsonPath("$.data.providers").isArray());
    }

    @Test
    @DisplayName("两个用户的配置互不影响")
    void twoUsers_doNotAffectEachOther() throws Exception {
        mvc.perform(post("/api/llm/my")
                .header("Authorization", bearer(aliceToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"provider\":\"deepseek\",\"model\":\"alice-model\","
                    + "\"apiKey\":\"" + ALICE_KEY + "\"}"))
            .andExpect(jsonPath("$.code").value(0));

        mvc.perform(post("/api/llm/my")
                .header("Authorization", bearer(bobToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"provider\":\"minimax\",\"model\":\"bob-model\","
                    + "\"apiKey\":\"" + BOB_KEY + "\"}"))
            .andExpect(jsonPath("$.code").value(0));

        mvc.perform(get("/api/llm/my")
                .header("Authorization", bearer(aliceToken)))
            .andExpect(jsonPath("$.data.provider").value("deepseek"))
            .andExpect(jsonPath("$.data.model").value("alice-model"))
            .andExpect(jsonPath("$.data.saved.deepseek.hasKey").value(true))
            .andExpect(jsonPath("$.data.saved.minimax.hasKey").value(false));

        mvc.perform(get("/api/llm/my")
                .header("Authorization", bearer(bobToken)))
            .andExpect(jsonPath("$.data.provider").value("minimax"))
            .andExpect(jsonPath("$.data.model").value("bob-model"))
            .andExpect(jsonPath("$.data.saved.minimax.hasKey").value(true))
            .andExpect(jsonPath("$.data.saved.deepseek.hasKey").value(false));
    }

    @Test
    @DisplayName("普通用户仍不能修改全局模型配置")
    void normalUser_cannotUpdateGlobalConfig() throws Exception {
        mvc.perform(post("/api/llm")
                .header("Authorization", bearer(aliceToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"provider\":\"deepseek\",\"model\":\"hijack\"}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @DisplayName("用户 A 保存后，用户 B 看不到 A 的任何配置")
    void userB_cannotSeeUserAConfig() throws Exception {
        mvc.perform(post("/api/llm/my")
                .header("Authorization", bearer(aliceToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"provider\":\"deepseek\",\"model\":\"alice-model\","
                    + "\"apiKey\":\"" + ALICE_KEY + "\"}"))
            .andExpect(jsonPath("$.code").value(0));

        mvc.perform(get("/api/llm/my")
                .header("Authorization", bearer(bobToken)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.provider").value("minimax"))
            .andExpect(jsonPath("$.data.model").value(""))
            .andExpect(jsonPath("$.data.hasKey").value(false))
            .andExpect(jsonPath("$.data.keySource").value("none"))
            .andExpect(jsonPath("$.data.savedByUser.provider").value(""))
            .andExpect(jsonPath("$.data.savedByUser.saved.deepseek.model").value(""))
            .andExpect(jsonPath("$.data.savedByUser.saved.deepseek.hasKey").value(false))
            .andExpect(jsonPath("$.data.savedByUser.saved.deepseek.maskedKey").value(""))
            .andExpect(jsonPath("$.data.userConfigured").value(false));
    }

    @Test
    @DisplayName("全局 Key 对普通用户完全不可见，测试连接直接报「请先填写自己的 Key」")
    void normalUser_cannotUseGlobalKey() throws Exception {
        saveGlobal("minimax", "global-model", GLOBAL_KEY);

        mvc.perform(get("/api/llm/my")
                .header("Authorization", bearer(aliceToken)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.provider").value("minimax"))
            .andExpect(jsonPath("$.data.model").value(""))
            .andExpect(jsonPath("$.data.hasKey").value(false))
            .andExpect(jsonPath("$.data.maskedKey").value(""))
            .andExpect(jsonPath("$.data.keySource").value("none"))
            .andExpect(jsonPath("$.data.globalImportAvailable").value(false));

        mvc.perform(post("/api/llm/my/test")
                .header("Authorization", bearer(aliceToken)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.ok").value(false))
            .andExpect(jsonPath("$.data.error", containsString("请先")));
    }

    @Test
    @DisplayName("用户 B 保存配置后，用户 A 仍然没有 Key")
    void userA_remainsWithoutKeyAfterBConfigures() throws Exception {
        saveGlobal("minimax", "global-model", GLOBAL_KEY);

        mvc.perform(post("/api/llm/my")
                .header("Authorization", bearer(bobToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"provider\":\"minimax\",\"model\":\"bob-model\","
                    + "\"apiKey\":\"" + BOB_KEY + "\"}"))
            .andExpect(jsonPath("$.code").value(0));

        mvc.perform(get("/api/llm/my")
                .header("Authorization", bearer(aliceToken)))
            .andExpect(jsonPath("$.data.hasKey").value(false))
            .andExpect(jsonPath("$.data.keySource").value("none"))
            .andExpect(jsonPath("$.data.savedByUser.saved.minimax.hasKey").value(false));
    }

    @Test
    @DisplayName("清空我的模型配置后，不再回退到全局配置")
    void normalUser_resetClearsOwnConfigWithoutGlobalFallback() throws Exception {
        saveGlobal("minimax", "global-model", GLOBAL_KEY);

        mvc.perform(post("/api/llm/my")
                .header("Authorization", bearer(aliceToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"provider\":\"deepseek\",\"model\":\"alice-model\","
                    + "\"apiKey\":\"" + ALICE_KEY + "\"}"))
            .andExpect(jsonPath("$.data.provider").value("deepseek"));

        mvc.perform(post("/api/llm/my/reset")
                .header("Authorization", bearer(aliceToken)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.provider").value("minimax"))
            .andExpect(jsonPath("$.data.model").value(""))
            .andExpect(jsonPath("$.data.hasKey").value(false))
            .andExpect(jsonPath("$.data.keySource").value("none"))
            .andExpect(jsonPath("$.data.savedByUser.provider").value(""))
            .andExpect(jsonPath("$.data.userConfigured").value(false));

        mvc.perform(get("/api/llm/my")
                .header("Authorization", bearer(aliceToken)))
            .andExpect(jsonPath("$.data.hasKey").value(false))
            .andExpect(jsonPath("$.data.savedByUser.saved.deepseek.model").value(""));
    }

    @Test
    @DisplayName("普通用户不能读取全局模型配置")
    void normalUser_cannotReadGlobalConfig() throws Exception {
        mvc.perform(get("/api/llm")
                .header("Authorization", bearer(aliceToken)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403));

        mvc.perform(get("/api/llm")
                .header("Authorization", bearer(adminToken)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    @DisplayName("普通用户通过 /my 切换模型后，/my 返回新模型")
    void normalUser_switchModelThroughMy() throws Exception {
        mvc.perform(post("/api/llm/my")
                .header("Authorization", bearer(aliceToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"provider\":\"deepseek\",\"model\":\"alice-model\","
                    + "\"apiKey\":\"" + ALICE_KEY + "\"}"))
            .andExpect(jsonPath("$.code").value(0));

        mvc.perform(post("/api/llm/my")
                .header("Authorization", bearer(aliceToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"model\":\"alice-model-2\"}"))
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.model").value("alice-model-2"));

        mvc.perform(get("/api/llm/my")
                .header("Authorization", bearer(aliceToken)))
            .andExpect(jsonPath("$.data.model").value("alice-model-2"));
    }

    @Test
    @DisplayName("普通用户不能调用全局连接测试与模型列表")
    void normalUser_cannotUseGlobalTestAndModels() throws Exception {
        mvc.perform(post("/api/llm/test")
                .header("Authorization", bearer(aliceToken)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403));

        mvc.perform(post("/api/llm/models")
                .header("Authorization", bearer(aliceToken)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @DisplayName("管理员可以把旧全局配置导入到自己的配置")
    void admin_canImportGlobalConfig() throws Exception {
        saveGlobal("minimax", "global-model", GLOBAL_KEY);

        mvc.perform(get("/api/llm/my")
                .header("Authorization", bearer(adminToken)))
            .andExpect(jsonPath("$.data.globalImportAvailable").value(true));

        mvc.perform(post("/api/llm/my/import-global")
                .header("Authorization", bearer(adminToken)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.data.provider").value("minimax"))
            .andExpect(jsonPath("$.data.model").value("global-model"))
            .andExpect(jsonPath("$.data.hasKey").value(true))
            .andExpect(jsonPath("$.data.keySource").value("user"))
            .andExpect(jsonPath("$.data.savedByUser.provider").value("minimax"))
            .andExpect(jsonPath("$.data.savedByUser.saved.minimax.hasKey").value(true));

        // 普通用户仍然看不到这份配置
        mvc.perform(get("/api/llm/my")
                .header("Authorization", bearer(aliceToken)))
            .andExpect(jsonPath("$.data.hasKey").value(false))
            .andExpect(jsonPath("$.data.savedByUser.provider").value(""));
    }

    @Test
    @DisplayName("非管理员不能导入全局配置")
    void normalUser_cannotImportGlobalConfig() throws Exception {
        saveGlobal("minimax", "global-model", GLOBAL_KEY);

        mvc.perform(post("/api/llm/my/import-global")
                .header("Authorization", bearer(aliceToken)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403));
    }
}
