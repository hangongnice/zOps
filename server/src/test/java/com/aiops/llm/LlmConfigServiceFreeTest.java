package com.aiops.llm;
import com.aiops.llm.LlmClient.LlmException;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

/**
 * 免费模型在用户配置解析中的优先级：
 * 普通用户无自备 Key 才用免费配置；管理员和有自备 Key 的用户始终走自己的配置。
 */
@SpringBootTest
@ActiveProfiles("test")
class LlmConfigServiceFreeTest {

    private static final long USER = 4001L;
    private static final long ADMIN = 4002L;
    private static final String FREE_KEY = "sk-platform-free-key-123456";
    private static final String SEARCH_KEY = "sk-free-user-search-key-123456";

    @Autowired LlmConfigService service;
    @Autowired FreeModelConfigService freeConfig;
    @Autowired SystemConfigService configService;

    @BeforeEach
    void clean() {
        LlmUserContext.clear();
        clearFreeConfig();
        clearUserConfig(USER);
        clearUserConfig(ADMIN);
    }

    @AfterEach
    void tearDown() {
        clearFreeConfig();
        clearUserConfig(USER);
        clearUserConfig(ADMIN);
        LlmUserContext.clear();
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

    private void clearUserConfig(long userId) {
        configService.set(LlmConfigService.userKey(userId, LlmConfigService.KEY_PROVIDER), "");
        configService.set(LlmConfigService.userSearchKey(userId,
            LlmConfigService.ProviderPreset.DEEPSEEK_ID), "");
        for (LlmConfigService.ProviderPreset p : LlmConfigService.ProviderPreset.ALL) {
            configService.set(LlmConfigService.userKey(userId,
                LlmConfigService.modelKey(p.getId())), "");
            configService.set(LlmConfigService.userKey(userId,
                LlmConfigService.keyKey(p.getId())), "");
            configService.set(LlmConfigService.userKey(userId,
                LlmConfigService.baseKey(p.getId())), "");
            configService.set(LlmConfigService.userKey(userId,
                LlmConfigService.ctxKey(p.getId())), "");
            configService.set(LlmConfigService.userKey(userId,
                LlmConfigService.effortKey(p.getId())), "");
        }
    }

    private void enableFree() {
        FreeModelConfigService.UpdateRequest req = new FreeModelConfigService.UpdateRequest();
        req.setEnabled(true);
        req.setProvider("deepseek");
        req.setModel("deepseek-chat");
        req.setApiKey(FREE_KEY);
        req.setContextWindow(64_000);
        req.setEffort("high");
        req.setDailyRequests(100);
        req.setDailyTokens(100_000L);
        req.setRatePerMinute(10);
        freeConfig.update(req, "tester");
    }

    @Test
    @DisplayName("普通用户没有自己的 Key：使用免费配置")
    void normalUserWithoutOwnKey_usesFree() {
        enableFree();
        LlmUserContext.set(USER);

        assertTrue(service.usingFreeModel());
        assertEquals("deepseek", service.provider());
        assertEquals("deepseek-chat", service.model());
        assertEquals(FREE_KEY, service.apiKey());
        assertEquals(64_000, service.contextWindow());
        assertEquals("high", service.effort());
        assertEquals("free", service.keySource());
        assertTrue(service.hasKey());

        // 平台免费模型不包含联网检索：不借用平台 Key
        assertEquals(null, service.webSearchApiKey());
        assertFalse(service.webSearchSupported());
    }

    @Test
    @DisplayName("只保存搜索 Key 的普通用户仍使用免费模型")
    void normalUserWithOnlySearchKey_keepsFreeModel() {
        enableFree();
        service.setWebSearchApiKeyForUser(USER, SEARCH_KEY, "user");

        String stored = configService.get(LlmConfigService.userSearchKey(
            USER, LlmConfigService.ProviderPreset.DEEPSEEK_ID));
        assertFalse(stored.isBlank(), "库里应有搜索 Key");
        assertNotEquals(SEARCH_KEY, stored, "搜索 Key 必须加密入库");
        assertFalse(stored.contains(SEARCH_KEY), "密文里不能包含明文");

        LlmUserContext.set(USER);
        assertTrue(service.usingFreeModel(), "搜索 Key 不应影响免费模型资格");
        assertTrue(service.webSearchSupported());
        assertEquals(SEARCH_KEY, service.webSearchApiKey());
        assertEquals(FREE_KEY, service.apiKey(), "模型调用仍应使用平台免费 Key");
        assertEquals("free", service.keySource());

        Object masked = service.snapshotForUser(USER).get("webSearchMaskedKey");
        assertTrue(masked instanceof String && !((String) masked).isBlank(),
            "快照应回显用户自己搜索 Key 的掩码");
    }

    @Test
    @DisplayName("用户自己的 DeepSeek 模型 Key 可回退为搜索 Key")
    void ownDeepSeekModelKey_fallsBackForWebSearch() {
        String modelKey = "sk-own-deepseek-model-key-123456";
        service.updateForUser(USER, new LlmConfigService.UpdateRequest(
            "deepseek", "deepseek-chat", modelKey, null, null, null), "user");

        LlmUserContext.set(USER);
        assertFalse(service.usingFreeModel());
        assertEquals(modelKey, service.webSearchApiKey());
        assertTrue(service.webSearchSupported());
    }

    @Test
    @DisplayName("既没有搜索 Key 也没有 DeepSeek 模型 Key：不支持联网检索")
    void noSearchKeyAndNoDeepSeekKey_webSearchUnsupported() {
        enableFree();
        LlmUserContext.set(USER);

        assertNull(service.webSearchApiKey());
        assertFalse(service.webSearchSupported());
    }

    @Test
    @DisplayName("普通用户有自己的 Key：不用免费模型")
    void normalUserWithOwnKey_usesOwn() {
        enableFree();
        service.updateForUser(USER, new LlmConfigService.UpdateRequest(
            "zhipu", "glm-4", "sk-my-own-key-123456", null, null, null), "user");

        LlmUserContext.set(USER);

        assertFalse(service.usingFreeModel());
        assertEquals("zhipu", service.provider());
        assertEquals("glm-4", service.model());
        assertEquals("sk-my-own-key-123456", service.apiKey());
        assertEquals("user", service.keySource());
    }

    @Test
    @DisplayName("管理员永远不用免费模型")
    void admin_neverUsesFree() {
        enableFree();
        LlmUserContext.set(ADMIN, true);

        assertFalse(service.usingFreeModel());
        LlmException e = assertThrows(LlmException.class, () -> service.apiKey());
        assertTrue(e.getMessage().contains("你自己的 API Key"));
    }

    @Test
    @DisplayName("免费模型未启用：普通用户仍需自己的 Key")
    void freeDisabled_normalUserNeedsOwnKey() {
        enableFree();
        FreeModelConfigService.UpdateRequest disable = new FreeModelConfigService.UpdateRequest();
        disable.setEnabled(false);
        freeConfig.update(disable, "tester");

        LlmUserContext.set(USER);

        assertFalse(service.usingFreeModel());
        assertThrows(LlmException.class, () -> service.apiKey());
    }

    @Test
    @DisplayName("限额未填导致启用失败：免费模型不可用")
    void incompleteLimits_freeUnavailable() {
        FreeModelConfigService.UpdateRequest req = new FreeModelConfigService.UpdateRequest();
        req.setEnabled(true);
        req.setProvider("deepseek");
        req.setModel("deepseek-chat");
        req.setApiKey(FREE_KEY);

        assertThrows(BizException.class, () -> freeConfig.update(req, "tester"));
        assertFalse(freeConfig.enabled());

        LlmUserContext.set(USER);
        assertFalse(service.usingFreeModel());
        assertThrows(LlmException.class, () -> service.apiKey());
    }

    @Test
    @DisplayName("免费用户的快照不暴露平台 Key 掩码")
    void snapshotForUser_freeModel_hidesMaskedKeys() {
        enableFree();

        java.util.Map<String, Object> m = service.snapshotForUser(USER);

        assertEquals("", m.get("maskedKey"));
        assertEquals("", m.get("webSearchMaskedKey"));
        assertEquals(true, m.get("hasKey"), "hasKey 保留 true 表示有可用 Key");
        assertEquals("free", m.get("keySource"));
    }

    @Test
    @DisplayName("snapshotForUser 暴露免费模型状态")
    void snapshotForUser_containsFreeModel() {
        enableFree();

        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> free = (java.util.Map<String, Object>)
            service.snapshotForUser(USER).get("freeModel");

        assertEquals(true, free.get("available"));
        assertEquals(true, free.get("usingFree"));
        assertEquals("deepseek", free.get("provider"));
        assertEquals("deepseek-chat", free.get("model"));
        assertEquals(100, free.get("dailyRequests"));
        assertEquals(100_000L, free.get("dailyTokens"));
        assertEquals(10, free.get("ratePerMinute"));
    }

    @Test
    @DisplayName("各厂商的 Key 分开存：切换厂商能取回自己的，清非当前厂商不动开关")
    @SuppressWarnings("unchecked")
    void savedByProvider_keepsEachProviderOwnKey() {
        FreeModelConfigService.UpdateRequest mini = new FreeModelConfigService.UpdateRequest();
        mini.setProvider("minimax");
        mini.setModel("MiniMax-Text-01");
        mini.setApiKey("sk-minimax-key-000111");
        freeConfig.update(mini, "tester");

        FreeModelConfigService.UpdateRequest ds = new FreeModelConfigService.UpdateRequest();
        ds.setProvider("deepseek");
        ds.setModel("deepseek-chat");
        ds.setApiKey(FREE_KEY);
        ds.setEnabled(true);
        ds.setDailyRequests(100);
        ds.setDailyTokens(100_000L);
        ds.setRatePerMinute(10);
        freeConfig.update(ds, "tester");

        Map<String, Object> saved = freeConfig.savedByProvider();
        Map<String, Object> miniSaved = (Map<String, Object>) saved.get("minimax");
        Map<String, Object> dsSaved = (Map<String, Object>) saved.get("deepseek");
        Map<String, Object> volcSaved = (Map<String, Object>) saved.get("volcengine");

        assertEquals("MiniMax-Text-01", miniSaved.get("model"));
        assertFalse(((String) miniSaved.get("maskedKey")).isBlank());
        assertEquals("deepseek-chat", dsSaved.get("model"));
        assertEquals("", volcSaved.get("maskedKey"));
        assertEquals(false, volcSaved.get("configured"));

        // 当前生效的是 deepseek；清 minimax 的 Key 不能把平台开关一起关掉
        assertEquals("deepseek", freeConfig.provider());
        freeConfig.clearKey("minimax", "tester");
        assertNull(freeConfig.apiKeyOf("minimax"));
        assertTrue(freeConfig.rawEnabled());
        assertEquals(FREE_KEY, freeConfig.apiKeyOf("deepseek"));

        // 清当前厂商才关开关
        freeConfig.clearKey("deepseek", "tester");
        assertFalse(freeConfig.rawEnabled());
        assertNull(freeConfig.apiKeyOf("deepseek"));
    }
}
