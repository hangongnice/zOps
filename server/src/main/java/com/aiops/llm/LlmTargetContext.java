package com.aiops.llm;

/**
 * 「测试连接」用的临时调用目标：厂商、模型、Key、地址都由调用方现给，
 * 不改动已保存的配置，也不落库。
 *
 * <p>只在当前线程生效，和 {@link LlmUserContext}、{@link LlmThinkingContext}
 * 一样用完必须还原，避免线程池复用时串到别的请求。
 */
public final class LlmTargetContext {

    public record Target(String provider, String model, String apiKey, String customBaseUrl) {
    }

    private static final ThreadLocal<Target> CURRENT = new ThreadLocal<>();

    private LlmTargetContext() {
    }

    public static void set(Target target) {
        if (target == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(target);
        }
    }

    public static Target current() {
        return CURRENT.get();
    }

    public static void restore(Target previous) {
        if (previous == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(previous);
        }
    }

    public static void clear() {
        CURRENT.remove();
    }
}
