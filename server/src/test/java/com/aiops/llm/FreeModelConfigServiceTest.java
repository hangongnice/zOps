package com.aiops.llm;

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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 免费模型配置的保存、启用校验与 Key 加密。 */
@SpringBootTest
@ActiveProfiles("test")
class FreeModelConfigServiceTest {

    @Autowired FreeModelConfigService service;
    @Autowired SystemConfigService configService;

    @BeforeEach
    void clean() {
        clearFreeConfig();
    }

    @AfterEach
    void tearDown() {
        clearFreeConfig();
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

    private static FreeModelConfigService.UpdateRequest fullRequest() {
        FreeModelConfigService.UpdateRequest req = new FreeModelConfigService.UpdateRequest();
        req.setEnabled(true);
        req.setProvider("deepseek");
        req.setModel("deepseek-chat");
        req.setApiKey("sk-free-test-key-123456");
        req.setDailyRequests(100);
        req.setDailyTokens(100_000L);
        req.setRatePerMinute(10);
        return req;
    }

    @Test
    @DisplayName("未配置时不可用")
    void notConfigured_disabled() {
        assertFalse(service.rawEnabled());
        assertFalse(service.configured());
        assertFalse(service.enabled());
    }

    @Test
    @DisplayName("配置齐全并启用后可用，Key 以密文入库")
    void saveAndEnable_worksAndKeyEncrypted() {
        service.update(fullRequest(), "admin");

        assertTrue(service.enabled());
        assertEquals("deepseek", service.provider());
        assertEquals("deepseek-chat", service.model());
        assertEquals(100, service.dailyRequests());
        assertEquals(100_000L, service.dailyTokens());
        assertEquals(10, service.ratePerMinute());

        String stored = configService.get(FreeModelConfigService.keyKey("deepseek"));
        assertFalse(stored.isBlank(), "Key 应已保存");
        assertNotEquals("sk-free-test-key-123456", stored, "库里不能是明文");
        assertFalse(stored.contains("sk-free-test-key-123456"), "库里不能包含明文");
        assertEquals("sk-free-test-key-123456", service.apiKey(), "读取时应能解密回明文");

        String masked = service.maskedKey();
        assertNotEquals("sk-free-test-key-123456", masked, "掩码不能是明文");
        assertTrue(masked.contains("****"));
    }

    @Test
    @DisplayName("缺限额时启用被拒绝")
    void enableWithoutLimits_rejected() {
        FreeModelConfigService.UpdateRequest req = fullRequest();
        req.setDailyRequests(null);
        req.setDailyTokens(null);

        BizException e = assertThrows(BizException.class, () -> service.update(req, "admin"));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("三项限额"));
        assertFalse(service.enabled());
    }

    @Test
    @DisplayName("缺 Key 时启用被拒绝")
    void enableWithoutKey_rejected() {
        FreeModelConfigService.UpdateRequest req = fullRequest();
        req.setApiKey(null);

        BizException e = assertThrows(BizException.class, () -> service.update(req, "admin"));
        assertEquals(400, e.getCode());
        assertFalse(service.enabled());
    }

    @Test
    @DisplayName("自定义渠道缺接口地址时启用被拒绝")
    void enableCustomWithoutBase_rejected() {
        FreeModelConfigService.UpdateRequest req = fullRequest();
        req.setProvider("custom");
        req.setCustomBaseUrl(null);

        BizException e = assertThrows(BizException.class, () -> service.update(req, "admin"));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("接口地址"));
        assertFalse(service.enabled());
    }

    @Test
    @DisplayName("非自定义厂商保存时清空历史遗留的接口地址")
    void nonCustomProvider_clearsPollutedBase() {
        configService.set(FreeModelConfigService.baseKey("deepseek"),
            "https://polluted.example/v1");

        service.update(fullRequest(), "admin");

        assertEquals("", service.customBaseUrl(), "非 custom 厂商不应保留任何 base");
    }

    @Test
    @DisplayName("切换厂商时，空串沿用该厂商已保存的模型名")
    void blankModelOnProviderSwitchKeepsTargetValue() {
        service.update(fullRequest(), "admin"); // deepseek + deepseek-chat

        FreeModelConfigService.UpdateRequest other = fullRequest();
        other.setProvider("minimax");
        other.setModel("minimax-model");
        service.update(other, "admin"); // 当前厂商变成 minimax

        FreeModelConfigService.UpdateRequest blank = new FreeModelConfigService.UpdateRequest();
        blank.setProvider("deepseek");
        blank.setModel("");
        service.update(blank, "admin");

        assertEquals("deepseek-chat", service.model(), "切回 deepseek 时不能把它的模型名清空");
    }

    @Test
    @DisplayName("同一厂商下清空输入框仍然可以清除模型名")
    void blankModelOnSameProviderClears() {
        service.update(fullRequest(), "admin");

        FreeModelConfigService.UpdateRequest blank = new FreeModelConfigService.UpdateRequest();
        blank.setProvider("deepseek");
        blank.setModel("");
        service.update(blank, "admin");

        assertEquals("", service.model(), "同一厂商下的空串是显式清除");
    }

    @Test
    @DisplayName("切回自定义渠道时，空串不覆盖它已保存的模型名与接口地址")
    void blankCustomFieldsOnProviderSwitchKeepTargetValues() {
        FreeModelConfigService.UpdateRequest first = fullRequest();
        first.setProvider("custom");
        first.setModel("my-model");
        first.setCustomBaseUrl("https://llm.example.com/v1");
        service.update(first, "admin");

        FreeModelConfigService.UpdateRequest leave = new FreeModelConfigService.UpdateRequest();
        leave.setProvider("deepseek");
        service.update(leave, "admin");

        FreeModelConfigService.UpdateRequest blank = new FreeModelConfigService.UpdateRequest();
        blank.setProvider("custom");
        blank.setModel("");
        blank.setCustomBaseUrl("");
        service.update(blank, "admin");

        assertEquals("my-model", configService.get(FreeModelConfigService.modelKey("custom")));
        assertEquals("https://llm.example.com/v1",
            configService.get(FreeModelConfigService.baseKey("custom")));
    }

    @Test
    @DisplayName("清空 Key 后不再可用")
    void clearKey_disables() {
        service.update(fullRequest(), "admin");
        assertTrue(service.enabled());

        service.clearKey("admin");

        assertFalse(service.rawEnabled(), "清除 Key 后开关应同步关闭");
        assertFalse(service.configured());
        assertFalse(service.enabled());
        assertEquals(null, service.apiKey());
    }
}
