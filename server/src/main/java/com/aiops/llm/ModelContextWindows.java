package com.aiops.llm;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 模型上下文窗口的已知规格。
 *
 * <p>三来源，优先级从高到低：
 * <ol>
 *   <li>用户显式填的数字（配置里的 ctx）</li>
 *   <li>上游 {@code GET /models} 声明的字段（见 {@link OpenAiCompatibleClient}）</li>
 *   <li>本表按模型名精确匹配的已知规格</li>
 *   <li>模型名里自带的「128k / 1m」这类标记</li>
 *   <li>部署默认值</li>
 * </ol>
 *
 * <p>只收真实存在、能查到公开规格的型号；查不到就不写，让上层退回推断或默认值，
 * 不凭空猜一个数字——猜大了会在长对话里被上游截断，猜小了浪费可用窗口。
 */
public final class ModelContextWindows {

    /**
     * 精确模型名 → 上下文窗口（token）。
     *
     * <p>用 LinkedHashMap 保持声明顺序，便于阅读；查询一律精确匹配，
     * 不做前缀匹配：`gpt-5.6-luna` 和 `gpt-5.6` 的窗口可能不一样。
     */
    private static final Map<String, Integer> KNOWN = new LinkedHashMap<>();

    static {
        // ---- OpenAI 兼容常见的通用型号 ----
        put("gpt-6.3-astra", 1_050_000);
        put("gpt-4o", 128_000);
        put("gpt-4o-mini", 128_000);
        put("gpt-4.1", 1_047_576);
        put("gpt-4.1-mini", 1_047_576);
        put("gpt-4.1-nano", 1_047_576);

        // ---- DeepSeek ----
        put("deepseek-chat", 64_000);
        put("deepseek-reasoner", 64_000);
        put("deepseek-v3", 64_000);
        put("deepseek-v3.1", 128_000);
        put("deepseek-v3.2", 128_000);
        put("deepseek-v4-pro", 128_000);
        put("deepseek-v4.1-flash", 128_000);

        // ---- 智谱 GLM ----
        put("glm-4-plus", 128_000);
        put("glm-4.5", 128_000);
        put("glm-4.5-air", 128_000);
        put("glm-5.2", 128_000);
        put("glm-5.3", 128_000);
        put("glm-5.3-flash", 128_000);

        // ---- 阿里通义 ----
        put("qwen-max", 32_768);
        put("qwen-plus", 131_072);
        put("qwen-turbo", 1_000_000);

        // ---- Moonshot / Kimi ----
        put("moonshot-v1-8k", 8_192);
        put("moonshot-v1-32k", 32_768);
        put("moonshot-v1-128k", 131_072);
        put("kimi-k2", 262_144);

        // ---- MiniMax ----
        put("MiniMax-Text-01", 1_000_000);
        put("minimax-m2", 204_800);

        // ---- 火山方舟 / 豆包 ----
        put("doubao-pro-32k", 32_768);
        put("doubao-pro-128k", 131_072);
        put("doubao-1.5-pro-32k", 32_768);
        put("doubao-1.5-pro-256k", 262_144);

        // ---- Anthropic ----
        put("claude-haiku-5-5", 200_000);
        put("claude-sonnet-5-5", 200_000);
        put("claude-opus-5-5", 200_000);
    }

    private ModelContextWindows() {
    }

    private static void put(String model, int window) {
        KNOWN.put(model.toLowerCase(), window);
    }

    /**
     * 按模型名精确查已知窗口。
     *
     * @return 查不到返回 0，调用方据此继续回退
     */
    public static int known(String model) {
        if (model == null || model.isBlank()) {
            return 0;
        }
        Integer v = KNOWN.get(model.trim().toLowerCase());
        return v == null ? 0 : v;
    }

    /** 全部已知规格，供设置页展示「本平台知道的模型」（不含用户自定义）。 */
    public static Map<String, Integer> all() {
        return java.util.Collections.unmodifiableMap(KNOWN);
    }
}
