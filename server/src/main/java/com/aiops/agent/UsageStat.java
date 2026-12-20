package com.aiops.agent;

/** 一轮排查的 token 用量和上下文占用，推给前端显示。 */
public record UsageStat(
    String model,
    int promptTokens,
    int completionTokens,
    int totalTokens,
    Integer cachedTokens,
    Integer reasoningTokens,
    int contextTokens,
    int contextWindow,
    int systemTokens,
    int toolsTokens,
    int messageTokens
) {
    @Override
    public String toString() {
        return "UsageStat{model=" + model
            + ", promptTokens=" + promptTokens
            + ", completionTokens=" + completionTokens
            + ", totalTokens=" + totalTokens
            + ", cachedTokens=" + cachedTokens
            + ", reasoningTokens=" + reasoningTokens
            + ", contextTokens=" + contextTokens
            + ", contextWindow=" + contextWindow
            + ", systemTokens=" + systemTokens
            + ", toolsTokens=" + toolsTokens
            + ", messageTokens=" + messageTokens
            + "}";
    }
}
