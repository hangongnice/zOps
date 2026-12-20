package com.aiops.agent;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 长任务的自控机制：额度快用完时提醒模型收尾。 */
class LongTaskGuardsTest {

    @Test
    void noticeGoesIntoLatestToolResult() {
        AgentLoop.Msg tool = AgentLoop.Msg.tool("c1", "ok");
        List<AgentLoop.Msg> h = new ArrayList<>(List.of(
            tool, new AgentLoop.Msg("user", "继续")));

        assertTrue(AgentLoop.injectControlNotice(h, AgentLoop.BUDGET_WRAPUP_NOTICE));
        assertTrue(tool.content.contains("优先收尾"), "提醒要落到最近一条工具结果里");
        assertFalse(h.get(1).content.contains("优先收尾"), "不能改用户消息");
    }

    @Test
    void noticeIsNotInjectedTwice() {
        AgentLoop.Msg tool = AgentLoop.Msg.tool("c1", "ok");
        List<AgentLoop.Msg> h = new ArrayList<>(List.of(tool));

        assertTrue(AgentLoop.injectControlNotice(h, AgentLoop.BUDGET_WRAPUP_NOTICE));
        assertFalse(AgentLoop.injectControlNotice(h, AgentLoop.BUDGET_WRAPUP_NOTICE));
        assertEquals(1, tool.content.split("系统提醒", -1).length - 1,
            "同一条提醒只该出现一次");
    }

    @Test
    void noToolMessageMeansNothingToAttachTo() {
        List<AgentLoop.Msg> h = new ArrayList<>(List.of(new AgentLoop.Msg("user", "你好")));
        assertFalse(AgentLoop.injectControlNotice(h, AgentLoop.BUDGET_WRAPUP_NOTICE));
    }
}
