package com.aiops.agent;

import com.aiops.agent.panel.AgentRole;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 被点名的部署专家要真正接管执行，而不是只多一段会诊文字。 */
class ExecutorPersonaTest {

    private static AgentRole deployRole() {
        return new AgentRole("deploy-fullstack", "全栈交付工程师", "desc",
            TaskMode.DEPLOY, "", 2, List.of("check"), List.of(),
            "#14b8a6", "你是全栈交付方向的工程师。", List.of("全栈"), List.of("release"), true);
    }

    @Test
    void personaIsAppendedToSystemPrompt() {
        List<AgentLoop.Msg> history = new ArrayList<>(List.of(
            new AgentLoop.Msg("system", "BASE"),
            new AgentLoop.Msg("user", "部署最新版本 emby 容器")));

        var out = AgentRunService.withExecutorPersona(history, deployRole());

        assertEquals(2, out.size());
        assertTrue(out.get(0).content.startsWith("BASE"), "基础提示词必须保留");
        assertTrue(out.get(0).content.contains("本次执行者：全栈交付工程师"));
        assertTrue(out.get(0).content.contains("执行模式"));
        assertEquals("user", out.get(1).role);
        assertEquals("BASE", history.get(0).content, "不能改动原历史");
    }

    @Test
    void personaIsPrependedWhenNoSystemMessage() {
        List<AgentLoop.Msg> history = List.of(new AgentLoop.Msg("user", "hi"));

        var out = AgentRunService.withExecutorPersona(new ArrayList<>(history), deployRole());

        assertEquals("system", out.get(0).role);
        assertTrue(out.get(0).content.contains("执行模式"));
    }
}
