package com.aiops.agent;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 思考模式（DeepSeek V4 / Kimi / MiMo）要求历史 assistant 消息回传 reasoning_content。
 *
 * <p>旧会话（升级前产生、或换过非思考模型）没有这段内容；空串会被 API 拒绝，
 * 必须补一个非空占位符，否则整轮请求 HTTP 400。
 */
class ReasoningEchoTest {

    @Test
    void backfillFillsOnlyAssistantMessages() {
        AgentLoop.Msg system = new AgentLoop.Msg("system", "规则");
        AgentLoop.Msg user = new AgentLoop.Msg("user", "装 docker");
        AgentLoop.Msg assistant = new AgentLoop.Msg("assistant", "先看系统");
        AgentLoop.Msg toolCall = new AgentLoop.Msg("assistant", null);
        toolCall.toolCallsJson = "[{\"id\":\"c1\"}]";
        AgentLoop.Msg tool = AgentLoop.Msg.tool("c1", "ok");

        List<AgentLoop.Msg> history = new java.util.ArrayList<>(
            List.of(system, user, assistant, toolCall, tool));

        assertTrue(AgentLoop.backfillReasoning(history));
        assertEquals(null, system.reasoningContent, "system 消息不该带 reasoning");
        assertEquals(null, user.reasoningContent, "user 消息不该带 reasoning");
        assertEquals(null, tool.reasoningContent, "tool 结果不该带 reasoning");
        assertEquals(AgentLoop.REASONING_PLACEHOLDER, assistant.reasoningContent);
        assertEquals(AgentLoop.REASONING_PLACEHOLDER, toolCall.reasoningContent);
        assertFalse(AgentLoop.REASONING_PLACEHOLDER.isBlank(), "占位符不能为空串");
    }

    @Test
    void existingReasoningIsKept() {
        AgentLoop.Msg a = new AgentLoop.Msg("assistant", "好");
        a.reasoningContent = "模型真实思考内容";

        assertFalse(AgentLoop.backfillReasoning(List.of(a)));
        assertEquals("模型真实思考内容", a.reasoningContent);
    }
}
