package com.aiops.llm;

/**
 * 思考（推理）强度的取值与默认值。
 *
 * <p>四档：低 / 中 / 高 / 最高，分别对应 OpenAI 风格的 {@code reasoning_effort}
 * 取值 low / medium / high / max。空串表示「不显式传」（部分厂商不认这个参数）。
 *
 * <p>默认档是「中」：既不是最省也不是最费，符合大多数人「要它想清楚一点，但别太慢」的预期。
 * 原来默认是「不传」，结果各厂商自己决定，同一个问题在不同厂商上思考深度差异很大。
 */
public final class ThinkingEffort {

    public static final String LOW = "low";
    public static final String MEDIUM = "medium";
    public static final String HIGH = "high";
    public static final String MAX = "max";

    /** 默认档：中。 */
    public static final String DEFAULT = MEDIUM;

    private ThinkingEffort() {
    }

    /** 是否是受支持的档位（空串也算，表示不显式传）。 */
    public static boolean isValid(String v) {
        if (v == null) {
            return true;
        }
        String s = v.trim().toLowerCase();
        return s.isEmpty() || LOW.equals(s) || MEDIUM.equals(s) || HIGH.equals(s) || MAX.equals(s);
    }

    /** 归一化：不认识的值一律回到默认档，而不是悄悄变成「不传」。 */
    public static String normalize(String v) {
        if (v == null) {
            return DEFAULT;
        }
        String s = v.trim().toLowerCase();
        return isValid(s) ? s : DEFAULT;
    }

    /** 给错误提示用的一句话。 */
    public static String options() {
        return "低 / 中 / 高 / 最高";
    }
}
