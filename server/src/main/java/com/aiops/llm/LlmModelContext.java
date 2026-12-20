package com.aiops.llm;

/**
 * 本轮调用使用的模型覆盖值（子代理可以单独指定一个更便宜的模型）。
 *
 * <p>为空表示沿用用户当前的模型。和 {@link LlmThinkingContext} 一样用 ThreadLocal：
 * 子代理在独立线程里跑，互不污染主对话。
 */
public final class LlmModelContext {

    private static final ThreadLocal<String> MODEL = new ThreadLocal<>();

    private LlmModelContext() {
    }

    public static void set(String model) {
        if (model == null || model.isBlank()) {
            MODEL.remove();
        } else {
            MODEL.set(model.trim());
        }
    }

    public static String get() {
        return MODEL.get();
    }

    public static void clear() {
        MODEL.remove();
    }
}
