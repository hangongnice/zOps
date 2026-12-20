package com.aiops.agent.tool;

import com.aiops.agent.TaskMode;
import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.audit.CommandAudit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ToolContextAuditSourceTest {

    @Test
    void defaultsToAgent() {
        assertEquals(CommandAudit.SOURCE_AGENT, new ToolContext("alice", 1L).auditSource());
    }

    @Test
    void explicitInspectIsKept() {
        ToolContext ctx = new ToolContext("alice", 1L, null, TaskMode.DIAGNOSE, false,
            CommandAudit.SOURCE_INSPECT);
        assertEquals(CommandAudit.SOURCE_INSPECT, ctx.auditSource());
    }

    @Test
    void blankFallsBackToAgent() {
        ToolContext ctx = new ToolContext("alice", 1L, null, TaskMode.DIAGNOSE, false, "  ");
        assertEquals(CommandAudit.SOURCE_AGENT, ctx.auditSource());
    }
    @Test
    void onlyAnExplicitExpertSessionCarriesDelegationIntoChildContexts() {
        ToolContext ctx = new ToolContext("alice", 1L);
        org.junit.jupiter.api.Assertions.assertFalse(ctx.withSessionId(9L).expertSession());
        ToolContext panel = ctx.withSession(9L, true).withEmitter(null)
            .withApprover(null).withCancellation(null);
        org.junit.jupiter.api.Assertions.assertTrue(panel.asSubagent("日志专家", 2).expertSession());
    }
}
