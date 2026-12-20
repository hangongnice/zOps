package com.aiops.llm;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 模型配置按厂商分别保存。
 *
 * <p>验证三件事：
 * <ol>
 *   <li>给 A 厂配好的 Key 与模型，切到 B 厂配置后再切回 A 时仍然保留</li>
 *   <li>切换厂商不会把 A 的 Key 写到 B 名下（写入以请求中的 provider 为准）</li>
 *   <li>升级前保存在全局键上的配置仍能读取（回退链保持有效）</li>
 * </ol>
 */
@SpringBootTest
@ActiveProfiles("test")
class LlmConfigServiceTest {

    @Autowired LlmConfigService service;
    @Autowired com.aiops.config.SystemConfigService configService;

    @BeforeEach
    void clean() {
        // 清掉测试可能留下的痕迹，保证每条用例从干净状态开始
        for (LlmConfigService.ProviderPreset p : LlmConfigService.ProviderPreset.ALL) {
            configService.set(LlmConfigService.modelKey(p.getId()), "");
            configService.set(LlmConfigService.keyKey(p.getId()), "");
            configService.set(LlmConfigService.baseKey(p.getId()), "");
            configService.set(LlmConfigService.effortKey(p.getId()), "");
        }
        configService.set(LlmConfigService.KEY_MODEL, "");
        configService.set(LlmConfigService.KEY_API_KEY_ENC, "");
        configService.set(LlmConfigService.KEY_CUSTOM_BASE_URL, "");
        configService.set(LlmConfigService.KEY_WEB_SEARCH, "");
        configService.set(LlmConfigService.SEARCH_CREDENTIAL, "");
    }

    private void save(String provider, String model, String key) {
        service.update(new LlmConfigService.UpdateRequest(provider, model, key, null, null, null), "tester");
    }

    @Test
    @DisplayName("切来切去，每家的 Key 与模型都还在")
    void switchingProviders_keepsEachOnesSettings() {
        save("minimax", "MiniMax-M3", "sk-minimax-key-0001");
        save("opencode-go", "deepseek-v4.1-flash", "sk-opencode-key-0002");

        // 切回 minimax：还是它自己那套
        service.update(new LlmConfigService.UpdateRequest("minimax", null, null, null, null, null), "tester");
        assertEquals("minimax", service.provider());
        assertEquals("MiniMax-M3", service.model(), "切回来应当带出 minimax 自己存的模型名");
        assertEquals("sk-minimax-key-0001", service.apiKey(), "Key 也应当是它自己那把");

        // 再切到 opencode-go：换回它那套
        service.update(new LlmConfigService.UpdateRequest("opencode-go", null, null, null, null, null), "tester");
        assertEquals("deepseek-v4.1-flash", service.model());
        assertEquals("sk-opencode-key-0002", service.apiKey());
    }

    @Test
    @DisplayName("保存时以请求里的厂商为准，不会写错到别家名下")
    void save_writesUnderRequestedProvider_notTheActiveOne() {
        save("minimax", "m1", "key-m1");

        // 界面切到 opencode-go 并保存它自己的 Key
        save("opencode-go", "m2", "key-m2");

        // minimax 那套必须原封不动
        assertEquals("key-m1", service.apiKeyOf("minimax"),
            "给 opencode-go 存 Key 不该动到 minimax 的");
        assertEquals("m1", service.modelOf("minimax"));
        assertEquals("key-m2", service.apiKeyOf("opencode-go"));
    }

    @Test
    @DisplayName("快照里带出每个厂商各自存了什么（界面据此回填）")
    void snapshot_exposesPerProviderSavedValues() {
        save("minimax", "MiniMax-M3", "sk-minimax-key-0001");

        Map<String, Object> snap = service.snapshot();
        @SuppressWarnings("unchecked")
        Map<String, Object> saved = (Map<String, Object>) snap.get("saved");
        @SuppressWarnings("unchecked")
        Map<String, Object> mini = (Map<String, Object>) saved.get("minimax");

        assertEquals("MiniMax-M3", mini.get("model"));
        assertEquals(Boolean.TRUE, mini.get("hasKey"));
        assertTrue(((String) mini.get("maskedKey")).startsWith("sk-min"),
            "只给掩码，不能回明文：" + mini.get("maskedKey"));

        @SuppressWarnings("unchecked")
        Map<String, Object> other = (Map<String, Object>) saved.get("zhipu");
        assertEquals(Boolean.FALSE, other.get("hasKey"), "没配过的厂商应当是 hasKey=false");
    }

    @Test
    @DisplayName("升级前存在老全局键上的配置仍能读到（回退链不能断）")
    void legacyGlobalKey_stillReadable() {
        // 模拟升级前的数据：只有全局键
        configService.set(LlmConfigService.KEY_PROVIDER, "minimax");
        configService.set(LlmConfigService.KEY_MODEL, "老模型名");

        assertEquals("老模型名", service.model(),
            "老配置要能兜底读到，否则升级即丢配置");
    }

    @Test
    @DisplayName("清 Key 只清当前厂商，别家不受影响")
    void clearKey_onlyAffectsCurrentProvider() {
        save("minimax", "m1", "key-m1");
        save("opencode-go", "m2", "key-m2");

        service.update(new LlmConfigService.UpdateRequest("opencode-go", null, null, null, null, null), "tester");
        service.clearKey("tester");

        // apiKeyOf 的契约：没配过 / 已清掉 → null（调用方据此回退到环境变量）
        assertNull(service.apiKeyOf("opencode-go"), "当前厂商的 Key 应被清掉");
        assertFalse(service.hasKey());
        assertEquals("key-m1", service.apiKeyOf("minimax"), "别家的 Key 不该被动");
    }

    // ==================== 上下文窗口 ====================

    /**
     * 从模型名推断上下文窗口，避免使用与模型真实能力无关的固定全局值。
     */
    @Test
    void contextWindow_inferredFromModelName() {
        assertEquals(1048576, LlmConfigService.inferContextWindow("deepseek-flash[1M]"),
            "[1M] 要认出 1M");
        assertEquals(131072, LlmConfigService.inferContextWindow("xxx-128k"));
        assertEquals(32768, LlmConfigService.inferContextWindow("qwen_32K"));
        assertEquals(200 * 1024, LlmConfigService.inferContextWindow("moonshot-200k-preview"));
        assertNull(LlmConfigService.inferContextWindow("MiniMax-M3"),
            "看不出来时返回 null（回落配置默认），而不是瞎猜一个数");
        assertNull(LlmConfigService.inferContextWindow(""), "空模型名不猜");
        assertNull(LlmConfigService.inferContextWindow(null));
    }

    @Test
    void contextWindow_explicitSettingWins() {
        // 管理员显式设过就以它为准（推断只是省一次手填）
        save("minimax", "MiniMax-M3", "k");          // 看不出来的模型名
        service.update(new LlmConfigService.UpdateRequest(
            "minimax", "MiniMax-M3", null, null, 262144, null), "tester");

        assertEquals(262144, service.contextWindow());
        assertEquals(262144, service.contextWindowOf("minimax"));
    }

    @Test
    void contextWindow_perProvider_independent() {
        service.update(new LlmConfigService.UpdateRequest("minimax", null, null, null, 262144, null), "t");
        service.update(new LlmConfigService.UpdateRequest("deepseek", null, null, null, 1048576, null), "t");

        assertEquals(262144, service.contextWindowOf("minimax"));
        assertEquals(1048576, service.contextWindowOf("deepseek"));

        service.update(new LlmConfigService.UpdateRequest("minimax", null, null, null, null, null), "t");
        assertEquals("minimax", service.provider());
        assertEquals(262144, service.contextWindow(), "切回 minimax 仍是它自己的窗口");
    }

    @Test
    void contextWindow_zeroMeansClear_fallsBackToInference() {
        service.update(new LlmConfigService.UpdateRequest("minimax", "MiniMax-M3[1M]", null, null, 4096, null), "t");
        assertEquals(4096, service.contextWindow());

        // <=0 表示清空 → 回到按模型名推断
        service.update(new LlmConfigService.UpdateRequest("minimax", "MiniMax-M3[1M]", null, null, 0, null), "t");
        assertEquals(1048576, service.contextWindow(), "清空后应按模型名推断出 1M");
        assertEquals(0, service.contextWindowOf("minimax"), "0 = 没显式设过");
    }

    // ==================== 思考强度 ====================

    /**
     * 思考强度按厂商存、按厂商读；取值只认 low / medium / high / max / 空。
     *
     * <p>默认是空串 ——
     * <b>请求里不传这个参数</b>，因为并非所有 OpenAI 兼容渠道都认它（传了可能 400）。
     */
    @Test
    void effort_perProvider_andValidated() {
        assertEquals("", service.effort(), "默认应当是空串（= 不传该参数）");

        service.update(new LlmConfigService.UpdateRequest("minimax", null, null, null, null, "low"), "t");
        service.update(new LlmConfigService.UpdateRequest("deepseek", null, null, null, null, "high"), "t");
        service.update(new LlmConfigService.UpdateRequest("zhipu", null, null, null, null, "max"), "t");

        assertEquals("high", service.effortOf("deepseek"));
        assertEquals("low", service.effortOf("minimax"));
        assertEquals("max", service.effortOf("zhipu"));

        // 切回 minimax：带出它自己的档位
        service.update(new LlmConfigService.UpdateRequest("minimax", null, null, null, null, null), "t");
        assertEquals("minimax", service.provider());
        assertEquals("low", service.effort());

        // 非法取值直接拒绝（免得给渠道传个它不认识的字符串）
        assertThrows(RuntimeException.class, () -> service.update(
            new LlmConfigService.UpdateRequest("minimax", null, null, null, null, "超高"), "t"));

        // 空串 = 清空 → 回到"默认不传"
        service.update(new LlmConfigService.UpdateRequest("minimax", null, null, null, null, ""), "t");
        assertEquals("", service.effort());
    }

    /**
     * 联网检索与当前模型解耦：搜索接口是 DeepSeek 独有的，
     * 所以只要存了 DeepSeek 密钥，哪怕当前在用 MiniMax 也能开。
     */
    @Test
    void webSearch_isDecoupledFromCurrentProvider() {
        save("deepseek", "deepseek-flash", "sk-deepseek");
        save("minimax", "MiniMax-M3", "sk-minimax");

        assertEquals("minimax", service.provider(), "当前用 MiniMax");
        assertTrue(service.webSearchSupported(), "有 DeepSeek 密钥就该可开");
        assertEquals("sk-deepseek", service.webSearchApiKey(),
            "检索必须用 DeepSeek 的密钥，不能拿 MiniMax 的 Key 去调");

        service.setWebSearchEnabled(true);
        assertTrue(service.webSearchEnabled());

        // 切回 DeepSeek 仍然可用；开关是全局意愿，不随厂商丢失
        service.update(new LlmConfigService.UpdateRequest("deepseek", null, null, null, null, null), "t");
        assertTrue(service.webSearchEnabled());
    }

    @Test
    void webSearch_canBeEnabledWithoutAnyKey() {
        save("minimax", "MiniMax-M3", "sk-minimax");

        assertFalse(service.webSearchSupported(), "没有 DeepSeek 密钥时这只是功能总闸");
        assertDoesNotThrow(() -> service.setWebSearchEnabled(true),
            "全局开关不依赖任何 Key：各用户用自己的 DeepSeek 密钥检索");
        assertTrue(service.webSearchRawEnabled());
        assertEquals(Boolean.TRUE, service.snapshot().get("webSearchRawEnabled"),
            "快照要暴露原始总开关，界面才能开关它");
        assertFalse(service.webSearchEnabled(), "没有可用密钥时实际仍是关闭");
    }

    @Test
    void webSearch_keyCanBeSavedWithoutSwitchingProvider() {
        save("minimax", "MiniMax-M3", "sk-minimax");
        assertFalse(service.webSearchSupported());

        service.setWebSearchApiKey("sk-deepseek-only");

        assertEquals("minimax", service.provider(), "存检索密钥不能把当前模型厂商切走");
        assertEquals("sk-deepseek-only", service.webSearchApiKey());
        assertTrue(service.webSearchSupported());
    }

    @Test void dedicatedSearchCredentialPreservesExistingModelKey() {
        save("deepseek", "deepseek-chat", "sample-key");
        String modelKey = configService.get(LlmConfigService.keyKey("deepseek"));
        service.setWebSearchApiKey("test-search-only");
        assertEquals(modelKey, configService.get(LlmConfigService.keyKey("deepseek")));
        assertEquals("test-search-only", service.webSearchApiKey());
    }
}
