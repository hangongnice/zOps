package com.aiops.agent;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 上下文构成估算的密度规则。
 *
 * <p>它唯一的用途是把"模型实际报的 prompt_tokens"切成三段比例，所以精度要求不高，
 * 但**量级**必须对：本项目的 system prompt 与工具描述都是中文，如果沿用英语的
 * 4 字符/token，中文段会被算成实际的四分之一，分段条会画成"对话没占多少"，
 * 而真相恰好相反。这几个用例就是钉住这件事的。
 */
class TokenEstimatorTest {

    @Test
    void emptyAndNull_priceZero() {
        assertEquals(0, TokenEstimator.estimate(null));
        assertEquals(0, TokenEstimator.estimate(""));
    }

    @Test
    void ascii_priceOneTokenPerFourChars() {
        // 5 个字符 → 1.25 → 向上取整 2
        assertEquals(2, TokenEstimator.estimate("hello"));
        assertEquals(1, TokenEstimator.estimate("hi"));
    }

    @Test
    void cjk_priceOneTokenPerChar() {
        // 中文大约一个字一个 token —— 这是与英文差四倍的地方，也是本测试的重点
        assertEquals(4, TokenEstimator.estimate("你好世界"));
        assertEquals(1, TokenEstimator.estimate("你"));
    }

    @Test
    void fullWidthPunctuation_countsAsWide() {
        // 中文标点在 Unicode 里归 COMMON，查 script 查不出来，得按区块判 ——
        // 漏掉的话标点会按 0.25 算，长段中文里会悄悄累积出一截误差
        assertEquals(2, TokenEstimator.estimate("，。"));
        assertEquals(3, TokenEstimator.estimate("你好，"));
    }

    @Test
    void halfWidthPunctuation_countsAsNarrow() {
        // 对照上面的用例：半角标点仍是英文密度，别把范围判宽了
        assertEquals(1, TokenEstimator.estimate("a, b"));
    }

    @Test
    void mixedText_addsBothDensities() {
        // 3 个 ASCII(0.75) + 2 个汉字(2.0) = 2.75 → 3
        assertEquals(3, TokenEstimator.estimate("abc你好"));
    }

    @Test
    void surrogatePairs_countAsOneCodePoint() {
        // emoji 占两个 char。按 char 遍历会把它算成 1.0，按码点才是 0.25 ——
        // 前者会把一段 emoji 估成四倍
        assertEquals(1, TokenEstimator.estimate("😀"));
    }

    @Test
    void estimateContext_splitsSystemFromMessages() {
        List<AgentLoop.Msg> history = List.of(
            new AgentLoop.Msg("system", "你是助手"),
            new AgentLoop.Msg("user", "你好"));

        TokenEstimator.Breakdown bd = TokenEstimator.estimateContext(history, "{\"type\":\"function\"}");

        // 两段都还要加上每条消息 4 token 的 role 框架开销
        assertEquals(8, bd.getSystemTokens(), "'你是助手' 4 token + 框架 4");
        assertEquals(6, bd.getMessageTokens(), "'你好' 2 token + 框架 4");
        // 19 个 ASCII 字符 → 4.75 → 5
        assertEquals(5, bd.getToolsTokens());
        assertEquals(19, bd.total());
    }

    @Test
    void estimateContext_toolCallArguments_countIntoMessages() {
        AgentLoop.Msg assistant = new AgentLoop.Msg("assistant", null);
        assistant.toolCallsJson = "{\"id\":\"c1\"}";

        TokenEstimator.Breakdown bd = TokenEstimator.estimateContext(List.of(assistant), "[]");

        // 工具调用意图是这轮对话产生的，归进"对话消息"而不是工具定义里 ——
        // 归错的话，聊得越久反倒显得工具定义在膨胀
        assertTrue(bd.getMessageTokens() > 4, "工具调用参数应计入对话消息");
        assertEquals(0, bd.getSystemTokens());
    }

    @Test
    void estimateContext_nullHistory_isTreatedAsEmpty() {
        TokenEstimator.Breakdown bd = TokenEstimator.estimateContext(null, null);
        assertEquals(0, bd.total());
    }

    // ==================== 思考过程也要占上下文 ====================

    @Test
    void estimateContext_reasoningContent_countsIntoMessages() {
        AgentLoop.Msg assistant = new AgentLoop.Msg("assistant", "查完了");
        assistant.reasoningContent = "我先看看磁盘占用，判断是不是满了";

        TokenEstimator.Breakdown bd = TokenEstimator.estimateContext(List.of(assistant), "[]");

        // 思考过程每轮都要原样发回请求体（推理模型强制要求），它占的上下文
        // 和正文一样真实。漏算会让"对话消息"这一段被系统性低估，
        // 而这正是用户判断"是不是该重开会话"的唯一依据。
        int reasoning = TokenEstimator.estimate(assistant.reasoningContent);
        assertTrue(reasoning > 0, "测试自身前提：这段思考过程应当估出非零 token");
        assertTrue(bd.getMessageTokens() >= reasoning,
            "messageTokens(" + bd.getMessageTokens() + ") 没有算上思考过程的 " + reasoning + " token");
    }

    @Test
    void estimateContext_reasoningContent_makesUpTheBulkAfterManyRounds() {
        // 典型场景：一轮里 AI 想得很多、说得很少（推理模型很常见）
        List<AgentLoop.Msg> history = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            AgentLoop.Msg m = new AgentLoop.Msg("assistant", "好的");
            m.reasoningContent = "推理内容".repeat(50); // 250 个汉字
            history.add(m);
        }

        TokenEstimator.Breakdown bd = TokenEstimator.estimateContext(history, "[]");

        // 正文只有 10 个"好的"（约 20 token），思考过程约 2500 token。
        // 不算思考过程的话，这一段会被低估一个数量级。
        assertTrue(bd.getMessageTokens() > 2000,
            "10 轮下来 messageTokens 只有 " + bd.getMessageTokens()
                + " —— 思考过程多半没算进去");
    }

    @Test
    void estimateContext_blankReasoning_isNotCounted() {
        AgentLoop.Msg m = new AgentLoop.Msg("assistant", "正文");
        m.reasoningContent = "   ";

        TokenEstimator.Breakdown bd = TokenEstimator.estimateContext(List.of(m), "[]");

        // 空白不该被当成内容计费 —— 与 content 的处理保持一致
        assertEquals(TokenEstimator.estimate("正文") + 4, bd.getMessageTokens());
    }

    @Test void imageHasNonZeroWindowCost() {
        var msg = new AgentLoop.Msg("user","hello");
        int text = TokenEstimator.estimateMessage(msg);
        msg.images = java.util.List.of("data:image/png;base64,fixture");
        org.junit.jupiter.api.Assertions.assertTrue(TokenEstimator.estimateMessage(msg)>text);
    }
}
