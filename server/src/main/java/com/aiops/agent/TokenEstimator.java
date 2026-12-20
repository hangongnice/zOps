package com.aiops.agent;

import java.util.List;

/** 粗略估算一段文字会占用多少 token（中文按整字算，英文按 1/4 算）。 */
final class TokenEstimator {
    private static final double WIDE_CHAR_TOKENS = 1.0;
    private static final double NARROW_CHAR_TOKENS = 0.25;
    private static final int ROLE_OVERHEAD = 4;

    private TokenEstimator() {
    }

    static class Breakdown {
        private final int systemTokens;
        private final int toolsTokens;
        private final int messageTokens;

        Breakdown(int systemTokens, int toolsTokens, int messageTokens) {
            this.systemTokens = systemTokens;
            this.toolsTokens = toolsTokens;
            this.messageTokens = messageTokens;
        }

        int total() {
            return systemTokens + toolsTokens + messageTokens;
        }

        int getSystemTokens() {
            return systemTokens;
        }

        int getToolsTokens() {
            return toolsTokens;
        }

        int getMessageTokens() {
            return messageTokens;
        }
    }

    static int estimate(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        double tokens = 0;

        int i = 0;
        while (i < text.length()) {
            int cp = text.codePointAt(i);
            tokens += isWide(cp) ? WIDE_CHAR_TOKENS : NARROW_CHAR_TOKENS;
            i += Character.charCount(cp);
        }
        return (int) Math.ceil(tokens);
    }

    static int estimateMessage(AgentLoop.Msg m) {
        int cost = estimate(m.content) + ROLE_OVERHEAD;
        // 只用于会话裁剪的图像预算，真实用量仍采用模型响应。
        if (m.images != null) cost += 1024 * m.images.size();
        if (m.toolCallsJson != null) {
            cost += estimate(m.toolCallsJson);
        }
        if (m.reasoningContent != null && !m.reasoningContent.isBlank()) {
            cost += estimate(m.reasoningContent);
        }
        return cost;
    }

    static Breakdown estimateContext(List<AgentLoop.Msg> history, String toolsJson) {
        int system = 0;
        int messages = 0;
        if (history != null) {
            for (AgentLoop.Msg m : history) {
                int cost = estimateMessage(m);
                if ("system".equals(m.role)) {
                    system += cost;
                } else {
                    messages += cost;
                }
            }
        }
        return new Breakdown(system, estimate(toolsJson), messages);
    }

    private static boolean isWide(int cp) {
        switch (Character.UnicodeScript.of(cp)) {
            case HAN:
            case HIRAGANA:
            case KATAKANA:
            case HANGUL:
                return true;
            default:
                break;
        }
        return (cp >= 0x3000 && cp <= 0x303F)
            || (cp >= 0xFE30 && cp <= 0xFE4F)
            || (cp >= 0xFF00 && cp <= 0xFF60)
            || (cp >= 0xFFE0 && cp <= 0xFFE6);
    }
}
