package com.aiops.agent;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 历史裁剪必须同时受条数和 token 预算约束。
 *
 * <p>仅按条数裁剪不够：一条工具结果最大约 7.5KB，多主机结果按「1500 字符 × 主机数」
 * 拼接且主机数不设上限，少量消息即可超出 128K 上下文，导致模型返回 400。
 */
class AgentLoopHistoryTrimTest {

    private static AgentLoop.Msg user(String text) {
        return new AgentLoop.Msg("user", text);
    }

    private static int tokensOf(List<AgentLoop.Msg> history) {
        int total = 0;
        for (AgentLoop.Msg m : history) {
            if (!"system".equals(m.role)) {
                total += TokenEstimator.estimateMessage(m);
            }
        }
        return total;
    }

    @Test
    void tokenBudgetKeepsNewestMessages() {
        List<AgentLoop.Msg> history = new ArrayList<>();
        history.add(new AgentLoop.Msg("system", "系统提示"));
        for (int i = 0; i < 10; i++) {
            history.add(user("第" + i + "条：" + "字".repeat(5000)));
        }

        AgentLoop.trimByTokens(history, 8000);

        assertTrue(tokensOf(history) <= 8000, "裁剪后仍超预算：" + tokensOf(history));
        assertTrue(history.get(history.size() - 1).content.contains("第9条"),
            "应保留最新一条");
        assertFalse(history.get(1).content.contains("第0条"),
            "最旧的消息应被裁掉");
    }

    @Test
    void neverLeavesOrphanToolMessageAtHead() {
        List<AgentLoop.Msg> history = new ArrayList<>();
        history.add(new AgentLoop.Msg("system", "系统提示"));
        AgentLoop.Msg assistant = new AgentLoop.Msg("assistant", "调用工具");
        assistant.toolCallsJson = "[{\"id\":\"c1\"}]";
        history.add(assistant);
        history.add(AgentLoop.Msg.tool("c1", "工具结果"));

        // 预算只够 tool 一条：必须把 assistant(tool_calls) 一起留下
        AgentLoop.trimByTokens(history, 1);

        assertEquals(3, history.size(), "assistant(tool_calls) 与 tool 必须成对保留");
        assertEquals("assistant", history.get(1).role);
    }

    @Test
    void keepsAtLeastLatestMessageWhenNothingFits() {
        List<AgentLoop.Msg> history = new ArrayList<>();
        history.add(new AgentLoop.Msg("system", "系统提示"));
        history.add(user("一条非常长的消息：" + "字".repeat(20000)));

        AgentLoop.trimByTokens(history, 100);

        assertEquals(2, history.size(), "至少保留最新一条，不能把本轮问题也裁掉");
        assertTrue(history.get(1).content.contains("一条非常长的消息"));
    }
}
