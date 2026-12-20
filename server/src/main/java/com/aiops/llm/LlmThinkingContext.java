package com.aiops.llm;

/**
 * 本轮对话的思考强度覆盖值（low / medium / high / max）。
 *
 * <p>为空表示沿用管理员在模型配置里设的默认 effort。用 ThreadLocal 传递，
 * 是因为模型调用发生在 AgentLoop 深处（还包含重试与流式退路），
 * 逐层加参数会把调用链污染得很厉害。
 */
public final class LlmThinkingContext {

    /** 前端允许提交的档位；"默认" 用空串表示。 */
    public static final java.util.Set<String> ALLOWED =
        java.util.Set.of("low", "medium", "high", "max");

    private static final ThreadLocal<String> LEVEL = new ThreadLocal<>();

    private LlmThinkingContext() {
    }

    /** 归一化：只有白名单里的值才生效，其它一律当作「未指定」。 */
    public static String normalize(String value) {
        if (value == null) {
            return "";
        }
        // Locale.ROOT：土耳其语等环境下默认 Locale 会把 I/i 映射成 ı/İ，档位会静默失配
        String v = value.trim().toLowerCase(java.util.Locale.ROOT);
        return ALLOWED.contains(v) ? v : "";
    }

    public static void set(String value) {
        String v = normalize(value);
        if (v.isEmpty()) {
            LEVEL.remove();
        } else {
            LEVEL.set(v);
        }
    }

    public static String get() {
        return LEVEL.get();
    }

    public static void clear() {
        LEVEL.remove();
    }
}
