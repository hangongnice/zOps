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

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 按用户隔离的模型配置：有用户上下文时只读该用户自己的配置，绝不回退全局。
 *
 * <p>同时保证写入只落在 {@code llm.user.<id>.*} 上，绝不污染管理员维护的全局键。
 */
@SpringBootTest
@ActiveProfiles("test")
class LlmConfigServiceUserTest {

    private static final long ALICE = 1001L;
    private static final long BOB = 1002L;
    private static final long[] USERS = {ALICE, BOB};

    @Autowired LlmConfigService service;
    @Autowired SystemConfigService configService;

    @BeforeEach
    void clean() {
        LlmUserContext.clear();
        for (LlmConfigService.ProviderPreset p : LlmConfigService.ProviderPreset.ALL) {
            configService.set(LlmConfigService.modelKey(p.getId()), "");
            configService.set(LlmConfigService.keyKey(p.getId()), "");
            configService.set(LlmConfigService.baseKey(p.getId()), "");
            configService.set(LlmConfigService.ctxKey(p.getId()), "");
            configService.set(LlmConfigService.effortKey(p.getId()), "");
            for (long userId : USERS) {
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
        for (long userId : USERS) {
            configService.set(LlmConfigService.userKey(userId, LlmConfigService.KEY_PROVIDER), "");
            configService.set(LlmConfigService.userKey(userId,
                LlmConfigService.KEY_WEB_SEARCH), "");
        }
        configService.set(LlmConfigService.KEY_PROVIDER, "");
        configService.set(LlmConfigService.KEY_MODEL, "");
        configService.set(LlmConfigService.KEY_API_KEY_ENC, "");
        configService.set(LlmConfigService.KEY_CUSTOM_BASE_URL, "");
        configService.set(LlmConfigService.KEY_WEB_SEARCH, "");
    }

    @Test
    void flashModelMatchesSavedProviderAndKeepsExplicitChoices() {
        LlmUserContext.set(ALICE);
        for (String provider : List.of("deepseek", "opencode-go")) {
            service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
                provider, "", "test-key", null, null, null), "alice");
            String expected = provider.equals("deepseek") ? "deepseek-flash" : "deepseek-v4.1-flash";
            assertEquals(expected, service.model());
            assertEquals(expected, service.snapshotForUser(ALICE).get("model"));
            service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
                provider, "deepseek-v4-pro", null, null, null, null), "alice");
            assertEquals("deepseek-v4-pro", service.model());
        }
        configService.set(LlmConfigService.userKey(ALICE, LlmConfigService.keyKey("opencode-go")), "invalid");
        assertTrue(assertThrows(LlmException.class, service::apiKey).getMessage().contains("重新保存"));
    }

    @Test
    void speechKeyAndSwitchAreSavedTogetherAndIsolatedByAccount() {
        assertFalse(service.speechEnabled(ALICE));
        assertThrows(BizException.class, () -> service.configureSpeech(ALICE, true, null));
        try {
            service.configureSpeech(ALICE, true, "test-speech-key");
            assertTrue(service.speechEnabled(ALICE));
            assertEquals("test-speech-key", service.speechKey(ALICE));
            assertFalse(service.speechEnabled(BOB));
            assertNull(service.speechKey(BOB));
        } finally {
            service.configureSpeech(ALICE, false, null);
            configService.set(LlmConfigService.userSearchKey(ALICE, "deepseek"), "");
        }
    }

    @AfterEach
    void clearContext() {
        LlmUserContext.clear();
    }

    private void saveGlobal(String provider, String model, String key) {
        service.update(new LlmConfigService.UpdateRequest(provider, model, key, null, null, null),
            "admin");
    }

    private String global(String key) {
        return configService.get(key);
    }

    @Test
    @DisplayName("没有用户上下文时读全局配置")
    void noContext_readsGlobal() {
        saveGlobal("minimax", "global-model", "sk-global-key-123456");

        assertEquals("minimax", service.provider());
        assertEquals("global-model", service.model());
        assertEquals("sk-global-key-123456", service.apiKey());
    }

    @Test
    @DisplayName("用户配了自己的厂商/模型/Key 时优先用用户值")
    void userConfigured_wins() {
        saveGlobal("minimax", "global-model", "sk-global-key-123456");
        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            "deepseek", "user-model", "sk-user-key-123456",
            "https://user.example/v1", 65536, "high"), "alice");

        LlmUserContext.set(ALICE);

        assertEquals("deepseek", service.provider());
        assertEquals("user-model", service.model());
        assertEquals("sk-user-key-123456", service.apiKey());
        assertEquals("https://user.example/v1", service.customBaseUrl());
        assertEquals(65536, service.contextWindow());
        assertEquals("high", service.effort());
        assertEquals("user", service.keySource());
    }

    @Test
    @DisplayName("用户没有任何配置时，全局 Key 完全不可见")
    void userWithoutConfig_neverUsesGlobalKey() {
        saveGlobal("minimax", "global-model", "sk-global-key-123456");

        LlmUserContext.set(BOB);

        assertThrows(LlmException.class, () -> service.apiKey(),
            "用户上下文下绝不能回退全局 Key");
        assertFalse(service.hasKey());
        assertEquals("none", service.keySource());
        assertEquals("", service.maskedKey());
    }

    @Test
    @DisplayName("updateForUser 只写用户键，不污染全局键")
    void updateForUser_writesOnlyUserKeys() {
        saveGlobal("minimax", "global-model", "sk-global-key-123456");

        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            "deepseek", "user-model", "sk-user-key-123456", null, null, null), "alice");

        assertEquals("deepseek", global(LlmConfigService.userKey(
            ALICE, LlmConfigService.KEY_PROVIDER)));
        assertEquals("user-model", global(LlmConfigService.userKey(
            ALICE, LlmConfigService.modelKey("deepseek"))));
        String enc = global(LlmConfigService.userKey(
            ALICE, LlmConfigService.keyKey("deepseek")));
        assertFalse(enc.isBlank(), "用户 Key 应加密入库");
        assertNotEquals("sk-user-key-123456", enc, "库里不能存明文 Key");

        assertEquals("minimax", global(LlmConfigService.KEY_PROVIDER),
            "全局厂商不能被用户保存改掉");
        assertEquals("global-model", global(LlmConfigService.modelKey("minimax")),
            "全局模型不能被用户保存改掉");
        assertEquals("sk-global-key-123456", service.apiKeyOf("minimax"),
            "全局 Key 不能被用户保存改掉");
        assertTrue(global(LlmConfigService.keyKey("deepseek")).isBlank(),
            "用户 Key 不能写进全局键");
    }

    @Test
    void clearKeyRejectsMissingOrStaleProviderWithoutChangingEitherKey() {
        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            "minimax", "mini-model", "sk-mini-key", null, null, null), "alice");
        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            "deepseek", "deepseek-chat", "sk-ds-key", null, null, null), "alice");

        assertEquals(400, assertThrows(BizException.class,
            () -> service.clearKeyForUser(ALICE, false, null, "alice")).getCode());
        assertEquals(409, assertThrows(BizException.class,
            () -> service.clearKeyForUser(ALICE, false, "minimax", "alice")).getCode());

        LlmUserContext.set(ALICE);
        assertEquals("sk-mini-key", service.apiKeyOf("minimax"));
        assertEquals("sk-ds-key", service.apiKeyOf("deepseek"));
    }

    @Test
    @DisplayName("clearKeyForUser 只清用户键，用户随后没有任何 Key")
    void clearKeyForUser_clearsOnlyUserKey() {
        saveGlobal("deepseek", "global-model", "sk-global-key-123456");
        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            "deepseek", "user-model", "sk-user-key-123456", null, null, null), "alice");

        service.clearKeyForUser(ALICE, false, "deepseek", "alice");

        assertTrue(global(LlmConfigService.userKey(
            ALICE, LlmConfigService.keyKey("deepseek"))).isBlank(), "用户 Key 应被清掉");
        assertEquals("sk-global-key-123456", service.apiKeyOf("deepseek"),
            "全局 Key 不能被用户清掉");

        LlmUserContext.set(ALICE);
        assertThrows(LlmException.class, () -> service.apiKey(),
            "清掉自己的 Key 后不能再回退全局");
    }

    @Test
    @DisplayName("用户只配 Key：厂商用部署默认，模型不继承全局")
    void userOnlyKey_usesOwnKeyOnly() {
        saveGlobal("minimax", "global-model", "sk-global-key-123456");
        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            null, null, "sk-alice-only-key", null, null, null), "alice");

        LlmUserContext.set(ALICE);

        assertEquals("minimax", service.provider(), "没配厂商时用部署默认");
        assertEquals("", service.model(), "不能继承全局模型名");
        assertEquals("sk-alice-only-key", service.apiKey(), "Key 用用户自己的");
        assertEquals("user", service.keySource());
    }

    @Test
    @DisplayName("用户只配厂商：不回退全局厂商的模型名和地址")
    void userOnlyProvider_doesNotInheritGlobalModel() {
        saveGlobal("minimax", "global-model", "sk-global-key-123456");
        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            "deepseek", null, null, null, null, null), "alice");

        LlmUserContext.set(ALICE);

        assertEquals("deepseek", service.provider(), "厂商应优先用用户自己的");
        assertEquals("deepseek-flash", service.model(), "应使用 DeepSeek 官方模型 ID");
        assertEquals("", service.customBaseUrl(), "不能回退全局的旧版自定义地址");
        assertNull(service.apiKeyOf("deepseek"), "用户没配这个厂商的 Key");
        assertThrows(LlmException.class, () -> service.apiKey(),
            "没有自己的 Key 时必须失败，而不是回退全局");
    }

    @Test
    @DisplayName("用户只配模型：没有自己的 Key 时仍然失败")
    void userOnlyModel_hasNoGlobalKeyFallback() {
        saveGlobal("minimax", "global-model", "sk-global-key-123456");
        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            null, "user-model", null, null, null, null), "alice");

        LlmUserContext.set(ALICE);

        assertEquals("minimax", service.provider(), "没配厂商时用部署默认");
        assertEquals("user-model", service.model(), "模型用用户自己的");
        assertThrows(LlmException.class, () -> service.apiKey(),
            "没配 Key 时不能借用全局 Key");
    }

    @Test
    @DisplayName("自定义地址 + 没有自己的 Key：读取必须失败，且保存必须 400")
    void customWithoutOwnKey_isRejected() {
        saveGlobal("minimax", "global-model", "sk-global-key-123456");
        // 直接写入，模拟历史数据或绕过接口留下的状态
        configService.set(LlmConfigService.userKey(
            ALICE, LlmConfigService.KEY_PROVIDER), "custom");

        LlmUserContext.set(ALICE);
        assertThrows(LlmException.class, () -> service.apiKey(),
            "自定义地址绝不能回退全局 Key");

        LlmConfigService.UpdateRequest req = new LlmConfigService.UpdateRequest(
            "custom", "some-model", null, "https://alice.example/v1", null, null);
        BizException e = assertThrows(BizException.class,
            () -> service.updateForUser(ALICE, req, "alice"));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("API Key"), e.getMessage());
    }

    @Test
    @DisplayName("全局 custom 渠道：用户没配自己的 Key 时也不能用全局 Key")
    void globalCustomProvider_doesNotLeakKey() {
        // 管理员把全局渠道设成 custom，用户什么都没配
        service.update(new LlmConfigService.UpdateRequest("custom", "global-custom-model",
            "sk-global-custom-key", "https://global.example/v1", null, null), "admin");
        assertEquals("https://global.example/v1", global(LlmConfigService.baseKey("custom")),
            "前置条件：全局 custom 地址应已保存");

        LlmUserContext.set(BOB);

        assertThrows(LlmException.class, () -> service.apiKey(),
            "用户上下文下不能用全局 custom 的 Key");
    }

    @Test
    @DisplayName("用户自己配了 custom 地址却没有自己的 Key：读取必须失败")
    void userOwnCustomBaseWithoutOwnKey_throws() {
        saveGlobal("minimax", "global-model", "sk-global-key-123456");
        // 直接写入，模拟历史数据或绕过接口留下的状态
        configService.set(LlmConfigService.userKey(
            ALICE, LlmConfigService.KEY_PROVIDER), "custom");
        configService.set(LlmConfigService.userKey(
            ALICE, LlmConfigService.baseKey("custom")), "https://alice.example/v1");

        LlmUserContext.set(ALICE);
        assertThrows(LlmException.class, () -> service.apiKey(),
            "用户自己控制的自定义地址绝不能回退全局 Key");
    }

    @Test
    @DisplayName("自定义地址 + 自己的 Key：只用用户 Key，不碰全局 Key")
    void customWithOwnKey_usesUserKeyOnly() {
        saveGlobal("minimax", "global-model", "sk-global-key-123456");
        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            "custom", "some-model", "sk-alice-custom-key",
            "https://alice.example/v1", null, null), "alice");

        LlmUserContext.set(ALICE);

        assertEquals("sk-alice-custom-key", service.apiKey());
        assertNotEquals("sk-global-key-123456", service.apiKey());
        assertEquals("https://alice.example/v1", service.customBaseUrl());

        LlmUserContext.clear();
        assertEquals("sk-global-key-123456",
            service.apiKeyOf("minimax"), "全局 Key 不能被用户配置改掉");
    }

    @Test
    @DisplayName("用户显式清空 custom 地址：保存必须被 400 拒绝")
    void userExplicitlyClearsCustomBase_isRejected() {
        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            "custom", "some-model", "sk-alice-custom-key",
            "https://alice.example/v1", null, null), "alice");

        LlmConfigService.UpdateRequest req = new LlmConfigService.UpdateRequest(
            "custom", null, null, "", null, null);
        BizException e = assertThrows(BizException.class,
            () -> service.updateForUser(ALICE, req, "alice"));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("接口地址"), e.getMessage());
    }

    @Test
    @DisplayName("用户有 custom 地址但没有自己的 Key：保存必须被 400 拒绝")
    void userCustomBaseWithoutKey_isRejected() {
        // 直接写入，模拟历史数据留下的「有地址无 Key」状态
        configService.set(LlmConfigService.userKey(
            ALICE, LlmConfigService.KEY_PROVIDER), "custom");
        configService.set(LlmConfigService.userKey(
            ALICE, LlmConfigService.baseKey("custom")), "https://alice.example/v1");

        LlmConfigService.UpdateRequest req = new LlmConfigService.UpdateRequest(
            "custom", "some-model", null, null, null, null);
        BizException e = assertThrows(BizException.class,
            () -> service.updateForUser(ALICE, req, "alice"));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("API Key"), e.getMessage());
    }

    @Test
    @DisplayName("联网检索 Key 只读用户自己的：B 读不到 A 的 DeepSeek Key")
    void webSearchKey_isPerUser() {
        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            "deepseek", "alice-model", "sk-alice-deepseek-key", null, null, null), "alice");

        LlmUserContext.set(ALICE);
        assertEquals("sk-alice-deepseek-key", service.webSearchApiKey());
        assertTrue(service.webSearchSupported());

        LlmUserContext.set(BOB);
        assertNull(service.webSearchApiKey(), "B 不能读到 A 的搜索 Key");
        assertFalse(service.webSearchSupported());
    }

    @Test
    @DisplayName("只有官方自定义地址上的个人密钥可用于智能搜索")
    void searchRequiresOfficialCustomEndpoint() {
        configService.set(LlmConfigService.userSearchKey(ALICE, "deepseek"), "");
        LlmUserContext.set(ALICE);
        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            "custom", "model", "test-custom-key", "https://api.deepseek.com/v1", null, null), "alice");
        assertEquals("test-custom-key", service.webSearchApiKey());

        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            "custom", "model", "test-other-key", "https://models.example/v1/api.deepseek.com", null, null), "alice");
        assertFalse(service.webSearchSupported());
        assertThrows(BizException.class, () -> service.setWebSearchEnabledForUser(ALICE, true, "alice"));
    }

    @Test
    @DisplayName("联网检索：全局开关、个人开关和自有 DeepSeek Key 都满足才生效")
    void webSearchEnabled_requiresUserOwnKeyAndGlobalSwitch() {
        configService.set(LlmConfigService.KEY_WEB_SEARCH, "true");
        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            "deepseek", "alice-model", "sk-alice-deepseek-key", null, null, null), "alice");
        service.setWebSearchEnabledForUser(ALICE, true, "alice");

        LlmUserContext.set(ALICE);
        assertTrue(service.webSearchEnabled(), "有自己的 Key、个人开关和总闸都开");

        service.setWebSearchEnabledForUser(ALICE, false, "alice");
        assertFalse(service.webSearchEnabled(), "个人开关关闭后不生效");

        LlmUserContext.set(BOB);
        assertFalse(service.webSearchEnabled(), "B 没有自己的 DeepSeek Key，总闸为开也不生效");
    }

    @Test
    @DisplayName("导入旧全局配置后 Key 加密入库，第二次导入被拒绝")
    void importGlobal_encryptsKeyAndRejectsSecondImport() {
        String plain = "fixture-for-user-import";
        saveGlobal("minimax", "global-model", plain);

        service.importGlobalForUser(ALICE, "alice");

        String stored = configService.get(LlmConfigService.userKey(
            ALICE, LlmConfigService.keyKey("minimax")));
        assertFalse(stored.isBlank(), "导入后用户库内应有 Key");
        assertNotEquals(plain, stored, "导入的 Key 必须加密入库");
        assertFalse(stored.contains(plain), "密文里不能包含明文");

        LlmUserContext.set(ALICE);
        assertEquals(plain, service.apiKey(), "解密后应能正常使用");
        LlmUserContext.clear();
        assertTrue(global(LlmConfigService.keyKey("minimax")).isBlank(),
            "导入后应清掉全局模型的 Key");
        assertTrue(global(LlmConfigService.KEY_API_KEY_ENC).isBlank(),
            "导入后应清掉旧版全局 Key");

        BizException e = assertThrows(BizException.class,
            () -> service.importGlobalForUser(ALICE, "alice"));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("已配置"), e.getMessage());
    }

    @Test
    @DisplayName("用户 A 配置后，用户 B 仍然没有任何 Key")
    void userAConfig_isInvisibleToUserB() {
        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            "deepseek", "alice-model", "sk-alice-key-123456", null, null, null), "alice");

        LlmUserContext.set(ALICE);
        assertEquals("sk-alice-key-123456", service.apiKey());

        LlmUserContext.set(BOB);
        assertThrows(LlmException.class, () -> service.apiKey(),
            "B 不能使用 A 的 Key");
        assertEquals("none", service.keySource());
    }

    @Test
    @DisplayName("resetForUser 后用户没有任何配置，也没有可用 Key")
    void resetForUser_clearsEverything() {
        saveGlobal("minimax", "global-model", "sk-global-key-123456");
        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            "deepseek", "user-model", "sk-user-key-123456",
            "https://user.example/v1", 65536, "high"), "alice");

        service.resetForUser(ALICE, "alice");
        LlmUserContext.set(ALICE);

        assertEquals("minimax", service.provider(), "回到部署默认厂商");
        assertEquals("", service.model());
        assertThrows(LlmException.class, () -> service.apiKey(),
            "清空后不能再回退全局 Key");
        assertEquals("", service.customBaseUrl());
        assertEquals("", service.effort());
        assertEquals(0, service.contextWindowOf("deepseek"), "用户显式设置的窗口应被清掉");

        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> snap = (java.util.Map<String, Object>)
            service.snapshotForUser(ALICE).get("savedByUser");
        assertEquals("", snap.get("provider"));
        assertEquals(Boolean.FALSE,
            service.snapshotForUser(ALICE).get("userConfigured"));
    }

    @Test
    @DisplayName("resetProviderForUser 只清指定厂商，当前厂商和其它厂商的 Key / 模型原样保留")
    void resetProviderForUser_clearsOnlyThatProvider() {
        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            "minimax", "mini-model", "sk-mini-key", null, 65536, "high"), "alice");
        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            "deepseek", "deepseek-chat", "sk-ds-key", null, 131072, "low"), "alice");

        service.resetProviderForUser(ALICE, "minimax", "alice");

        LlmUserContext.set(ALICE);
        assertEquals("deepseek", service.provider(), "清的不是当前厂商，当前厂商不能变");
        assertEquals("sk-ds-key", service.apiKey(), "DeepSeek 的 Key 要保留");
        assertEquals("deepseek-chat", service.model(), "DeepSeek 的模型要保留");
        assertEquals(131072, service.contextWindowOf("deepseek"));
        assertEquals("low", service.effortOf("deepseek"));

        assertEquals("", service.modelOf("minimax"), "MiniMax 的模型应被清掉");
        assertNull(service.apiKeyOf("minimax"), "MiniMax 的 Key 应被清掉");
        assertEquals("", service.customBaseUrlOf("minimax"), "MiniMax 的地址应被清掉");
        assertEquals(0, service.contextWindowOf("minimax"), "MiniMax 的窗口应被清掉");
        assertEquals("", service.effortOf("minimax"), "MiniMax 的强度应被清掉");
        assertEquals("deepseek", global(LlmConfigService.userKey(
            ALICE, LlmConfigService.KEY_PROVIDER)), "当前厂商指针不能被改动");

        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> saved = (java.util.Map<String, Object>)
            ((java.util.Map<String, Object>) service.snapshotForUser(ALICE).get("savedByUser")).get("saved");
        assertEquals(Boolean.FALSE, ((java.util.Map<?, ?>) saved.get("minimax")).get("hasKey"));
        assertEquals(Boolean.TRUE, ((java.util.Map<?, ?>) saved.get("deepseek")).get("hasKey"));
    }

    @Test
    @DisplayName("resetProviderForUser 清的正是当前厂商时退回部署默认厂商，其它厂商仍可用")
    void resetProviderForUser_clearsActiveProvider_fallsBackToDefault() {
        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            "deepseek", "deepseek-chat", "sk-ds-key", null, null, null), "alice");
        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            "minimax", "mini-model", "sk-mini-key", null, null, null), "alice");
        assertEquals("minimax", global(LlmConfigService.userKey(
            ALICE, LlmConfigService.KEY_PROVIDER)), "前置条件：当前厂商是 MiniMax");

        service.resetProviderForUser(ALICE, "minimax", "alice");

        LlmUserContext.set(ALICE);
        assertEquals("", global(LlmConfigService.userKey(
            ALICE, LlmConfigService.KEY_PROVIDER)), "当前厂商指针应被清掉");
        assertEquals("", service.modelOf("minimax"));
        assertNull(service.apiKeyOf("minimax"));
        assertEquals("sk-ds-key", service.apiKeyOf("deepseek"), "DeepSeek 的 Key 不受影响");

        // 生效厂商退回部署默认（测试环境的默认厂商恰好也是 MiniMax）；
        // MiniMax 已无密钥时必须明确失败，而不是借用别家的 Key 或报「厂商无效」
        LlmUserContext.clear();
        String deploymentDefault = service.provider();
        LlmUserContext.set(ALICE);
        assertEquals(deploymentDefault, service.provider(), "应退回部署默认厂商");
        if ("deepseek".equals(deploymentDefault)) {
            assertEquals("sk-ds-key", service.apiKey());
        } else {
            assertThrows(LlmException.class, () -> service.apiKey(),
                "默认厂商没有 Key 时必须明确失败，不能借用别家的 Key");
        }
    }

    @Test
    @DisplayName("resetProviderForUser 清掉最后一个厂商后，账号回到「未配置」状态")
    void resetProviderForUser_lastProvider_leavesAccountUnconfigured() {
        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            "minimax", "mini-model", "sk-mini-key", null, null, null), "alice");
        assertEquals(Boolean.TRUE, service.snapshotForUser(ALICE).get("userConfigured"));

        service.resetProviderForUser(ALICE, "minimax", "alice");

        LlmUserContext.set(ALICE);
        assertEquals(Boolean.FALSE, service.snapshotForUser(ALICE).get("userConfigured"));
        assertThrows(LlmException.class, () -> service.apiKey(), "清空后不能再回退全局 Key");
    }

    @Test
    @DisplayName("resetProviderForUser 未知厂商报 400，且不改动任何配置")
    void resetProviderForUser_unknownProvider_isRejected() {
        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            "minimax", "mini-model", "sk-mini-key", null, null, null), "alice");

        BizException e = assertThrows(BizException.class,
            () -> service.resetProviderForUser(ALICE, "no-such-provider", "alice"));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("厂商"), e.getMessage());

        LlmUserContext.set(ALICE);
        assertEquals("sk-mini-key", service.apiKey(), "被拒绝的调用不能清掉现有 Key");
        assertEquals("mini-model", service.model());
    }

    @Test
    @DisplayName("用户 Key 加密入库，且能正常解密使用")
    void userKey_isEncryptedAtRest() {
        String plain = "sk-user-secret-123456";
        service.updateForUser(ALICE, new LlmConfigService.UpdateRequest(
            "deepseek", "user-model", plain, null, null, null), "alice");

        String stored = configService.get(LlmConfigService.userKey(
            ALICE, LlmConfigService.keyKey("deepseek")));
        assertFalse(stored.isBlank(), "库里应有加密后的值");
        assertNotEquals(plain, stored, "库里不能是明文");
        assertFalse(stored.contains(plain), "密文里不能包含明文");

        LlmUserContext.set(ALICE);
        assertEquals(plain, service.apiKey(), "解密后应能正常使用");
    }

    @Test
    @DisplayName("全局 Key 同样加密入库，且能正常解密使用")
    void globalKey_isEncryptedAtRest() {
        String plain = "fixture-for-global-storage";
        saveGlobal("minimax", "global-model", plain);

        String stored = configService.get(LlmConfigService.keyKey("minimax"));
        assertFalse(stored.isBlank(), "库里应有加密后的值");
        assertNotEquals(plain, stored, "库里不能是明文");
        assertFalse(stored.contains(plain), "密文里不能包含明文");

        assertEquals(plain, service.apiKey(), "无上下文时解密后应能正常使用");
    }

    @Test
    @DisplayName("导入旧全局配置只复制当前生效的一套，且只有管理员自己能用")
    void importGlobal_copiesOnlyToTheUser() {
        saveGlobal("minimax", "global-model", "sk-global-key-123456");

        assertTrue(service.hasGlobalKey(), "有全局 Key 时应可导入");
        service.importGlobalForUser(ALICE, "alice");

        LlmUserContext.set(ALICE);
        assertEquals("minimax", service.provider());
        assertEquals("global-model", service.model());
        assertEquals("sk-global-key-123456", service.apiKey());
        assertEquals("user", service.keySource());

        LlmUserContext.set(BOB);
        assertThrows(LlmException.class, () -> service.apiKey(),
            "普通用户不能使用管理员导入的配置");
    }

    @Test
    @DisplayName("没有全局 Key 时导入报 400")
    void importGlobal_withoutGlobalKey_isRejected() {
        BizException e = assertThrows(BizException.class,
            () -> service.importGlobalForUser(ALICE, "alice"));
        assertEquals(400, e.getCode());
    }

    @Test
    @DisplayName("hasGlobalKey 临时按全局视角判断，并恢复原上下文")
    void hasGlobalKey_ignoresUserContext() {
        saveGlobal("minimax", "global-model", "sk-global-key-123456");

        LlmUserContext.set(ALICE);
        assertTrue(service.hasGlobalKey());
        assertEquals(ALICE, LlmUserContext.get(), "判断后要恢复用户上下文");
    }

    @Test
    @DisplayName("子智能体自动选模型：开关与授权列表按用户隔离，逗号列表去空去重")
    void subagentsAutoModelAndModels_arePerUser() {
        LlmUserContext.set(ALICE);
        configService.set(
            SystemConfigService.userSubagentsSettingKey(ALICE, "autoModel"), "true");
        configService.set(
            SystemConfigService.userSubagentsSettingKey(ALICE, "models"),
            "gpt-4o-mini, deepseek-chat , gpt-4o-mini,");

        assertTrue(service.subagentsAutoModel());
        assertEquals(List.of("gpt-4o-mini", "deepseek-chat"), service.subagentsModels(),
            "空的与重复的模型名应被丢掉，顺序保持");

        LlmUserContext.set(BOB);
        assertFalse(service.subagentsAutoModel(), "别的用户不该继承自动选模型开关");
        assertTrue(service.subagentsModels().isEmpty(), "别的用户不该看到别人的授权列表");

        // 收尾：Spring 上下文是共享的，别把开关留给后面的用例
        configService.set(SystemConfigService.userSubagentsSettingKey(ALICE, "autoModel"), "");
        configService.set(SystemConfigService.userSubagentsSettingKey(ALICE, "models"), "");
    }

    @Test
    void officialProvidersKeepUserKeysAndSavedModelsSeparate() {
        var ids = java.util.List.of("openai", "gemini", "bailian", "mimo", "kimi", "grok");
        var providers = service.providers();
        org.junit.jupiter.api.Assertions.assertEquals(List.of("deepseek", "bailian", "mimo", "kimi",
                "minimax", "volcengine", "zhipu", "opencode-go", "gemini", "openai", "grok", "custom"),
                providers.stream().map(p -> p.get("id")).toList());
        for (String id : ids) {
            var preset = LlmConfigService.ProviderPreset.byId(id);
            org.junit.jupiter.api.Assertions.assertTrue(preset.isUsable());
            org.junit.jupiter.api.Assertions.assertTrue(preset.getBaseUrl().startsWith("https://"));
            var draft = new LlmConfigService.UpdateRequest(id, "fixture-" + id, "test-key-" + id, null, null, null);
            service.updateForUser(ALICE, draft, "fixture");
        }
        for (String id : ids) {
            var request = new LlmConfigService.UpdateRequest(id, null, null, "https://ignored.invalid", null, null);
            var target = service.modelListTarget(ALICE, request);
            org.junit.jupiter.api.Assertions.assertEquals("test-key-" + id, target.apiKey());
            org.junit.jupiter.api.Assertions.assertEquals("", target.customBaseUrl());
            org.junit.jupiter.api.Assertions.assertThrows(BizException.class, () -> service.modelListTarget(BOB, request));
            org.junit.jupiter.api.Assertions.assertEquals("fixture-" + id,
                    configService.get(LlmConfigService.userKey(ALICE, LlmConfigService.modelKey(id))));
        }
    }

    @Test
    void adaptCompletionParametersWithoutChangingCustomChannelOrToolMessages() throws java.io.IOException {
        var client = new OpenAiCompatibleClient(new com.aiops.config.AppProperties.Llm(),
                tools.jackson.databind.json.JsonMapper.builder().build(), service, null);
        try {
            String input = """
                    {"model":"gpt-5","temperature":0.4,"reasoning_effort":"max","max_tokens":512,"messages":[],"tools":[]}
                    """;
            var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
            var deepseek = mapper.readTree(client.completionBody("deepseek",
                    input.replace("gpt-5", "deepseek-flash").replace("\"max\"", "\"medium\"")));
            org.junit.jupiter.api.Assertions.assertEquals("high", deepseek.path("reasoning_effort").asText());
            String astra = input.replace("gpt-5", "gpt-6.3-astra");
            var gpt = mapper.readTree(client.completionBody("openai", astra));
            org.junit.jupiter.api.Assertions.assertEquals("max", gpt.path("reasoning_effort").asText());
            org.junit.jupiter.api.Assertions.assertEquals(512, gpt.path("max_completion_tokens").asInt());
            org.junit.jupiter.api.Assertions.assertEquals("openai", OpenAiCompatibleClient.wireProvider("custom", "https://api.openai.com:443/v1/"));
            org.junit.jupiter.api.Assertions.assertEquals("custom", OpenAiCompatibleClient.wireProvider("custom", "https://api.openai.com.example.org/v1"));
            org.junit.jupiter.api.Assertions.assertEquals("grok", OpenAiCompatibleClient.wireProvider("custom", "https://api.x.ai/v1"));
            var openai = mapper.readTree(client.completionBody("openai", input));
            org.junit.jupiter.api.Assertions.assertEquals(512, openai.path("max_completion_tokens").asInt());
            org.junit.jupiter.api.Assertions.assertFalse(openai.has("max_tokens") || openai.has("temperature"));
            org.junit.jupiter.api.Assertions.assertEquals("high", openai.path("reasoning_effort").asText());
            org.junit.jupiter.api.Assertions.assertTrue(openai.path("tools").isArray());
            org.junit.jupiter.api.Assertions.assertFalse(client.completionBody("openai", input.replace("gpt-5", "gpt-4o")).contains("reasoning_effort"));
            for (String id : java.util.List.of("mimo", "kimi", "bailian", "minimax", "grok", "zhipu", "volcengine", "opencode-go")) {
                org.junit.jupiter.api.Assertions.assertFalse(client.completionBody(id, input).contains("reasoning_effort"));
            }
            org.junit.jupiter.api.Assertions.assertEquals("high", mapper.readTree(client.completionBody("gemini", input)).path("reasoning_effort").asText());
            org.junit.jupiter.api.Assertions.assertEquals(input, client.completionBody("custom", input));
            org.junit.jupiter.api.Assertions.assertEquals(input, client.completionBody("deepseek", input));
        } finally {
            client.close();
        }
    }
}
