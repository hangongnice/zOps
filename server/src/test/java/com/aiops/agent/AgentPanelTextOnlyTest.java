package com.aiops.agent;

import com.aiops.agent.panel.AgentRoleRegistry;
import com.aiops.agent.panel.ExpertPanelOrchestrator;
import com.aiops.agent.panel.PanelPlanner;
import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.config.AppProperties;
import com.aiops.llm.LlmClient;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.task.SyncTaskExecutor;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AgentPanelTextOnlyTest {
    @Test
    void explicitTextOnlyPanelReturnsSummaryWithoutRunningEitherToolPath() {
        AgentLoop loop = mock(AgentLoop.class, RETURNS_DEEP_STUBS);
        AgentSessionService sessions = mock(AgentSessionService.class);
        var users = mock(UserRepositories.UserRepo.class);
        var streams = mock(AgentStreamService.class);
        var model = mock(LlmClient.class);
        var panel = new ExpertPanelOrchestrator(model, new PanelPlanner(new AgentRoleRegistry()));
        var session = new AgentSession();
        session.setTaskMode("DIAGNOSE");
        session.setCollabMode("PANEL");
        var user = new SysUser();
        user.setId(4L);
        when(users.findByUsername("tester")).thenReturn(Optional.of(user));
        when(sessions.require(2L)).thenReturn(session);
        when(sessions.toMessages(eq(2L), isNull(), any())).thenReturn(List.of());
        when(sessions.contextFor(eq("tester"), isNull(), isNull(), eq(TaskMode.DIAGNOSE), anyString()))
            .thenReturn(new ToolContext("tester", null));
        when(model.chat(anyList())).thenAnswer(invocation -> {
            List<LlmClient.ChatMessage> messages = invocation.getArgument(0);
            return messages.getFirst().getContent().contains("会诊主持人") ? "文字汇总"
                : "专家意见\n---CHECK---\necho fixture\n---END---";
        });

        when(sessions.drainPending(2L)).thenReturn(List.of());
        var service = new AgentRunService(loop, sessions, new SyncTaskExecutor(), new AppProperties.Agent(),
            users, mock(com.aiops.host.HostService.class), null, panel, null, streams);
        service.chat(new AgentRunService.ChatInput(2L, "tester", session, null, null,
            "仅用文字完成会诊，不调用工具或读取主机，不执行命令。请从四个方向给出建议。",
            null, null, List.of("system", "network", "app", "security"), null));

        verifyNoInteractions(loop);
        verify(sessions, never()).seedEvidence(anyLong(), any(), any());
        verify(sessions).bumpRounds(2L);
        var event = ArgumentCaptor.forClass(AgentEvent.class);
        verify(streams, atLeastOnce()).publish(eq(2L), event.capture());
        assertEquals(4, event.getAllValues().stream().filter(e -> e instanceof AgentEvent.ExpertOpinion).count());
        assertEquals(List.of("文字汇总"), event.getAllValues().stream()
            .filter(AgentEvent.Final.class::isInstance)
            .map(e -> ((AgentEvent.Final) e).getText()).toList());
        assertFalse(service.isRunning(2L));
    }

    @Test
    void nominatedSecurityReviewerAndAssessmentRequestsStopAtTheSummary() {
        for (String key : List.of("deploy-security", "deploy-ops")) {
            AgentLoop loop = mock(AgentLoop.class);
            AgentSessionService sessions = mock(AgentSessionService.class);
            var users = mock(UserRepositories.UserRepo.class);
            var streams = mock(AgentStreamService.class);
            var model = mock(LlmClient.class);
            var panel = new ExpertPanelOrchestrator(model, new PanelPlanner(new AgentRoleRegistry()));
            var session = new AgentSession();
            session.setTaskMode("DEPLOY");
            session.setCollabMode("PANEL");
            var user = new SysUser();
            user.setId(4L);
            user.setStatus(1);
            when(users.findByUsername("tester")).thenReturn(Optional.of(user));
            when(sessions.require(2L)).thenReturn(session);
            when(sessions.toMessages(eq(2L), isNull(), any())).thenReturn(List.of());
            when(sessions.contextFor(eq("tester"), isNull(), isNull(), eq(TaskMode.DEPLOY), anyString()))
                .thenReturn(new ToolContext("tester", null));
            when(model.chat(anyList())).thenReturn("尚缺验收记录", "等待核实");
            when(sessions.drainPending(2L)).thenReturn(List.of());
            var service = new AgentRunService(loop, sessions, new SyncTaskExecutor(), new AppProperties.Agent(),
                users, mock(com.aiops.host.HostService.class), null, panel, null, streams);
            String request = key.equals("deploy-security") ? "检查交付前提" : "请只评审部署步骤，不要执行";
            service.chat(new AgentRunService.ChatInput(2L, "tester", session, null, null,
                request, null, null, List.of(key), null));
            verify(model,times(2)).chat(anyList());
            verifyNoInteractions(loop);
            verify(sessions).bumpRounds(2L);
            verify(sessions).setActiveExpert(2L,null);
            verify(streams).publish(eq(2L),isA(AgentEvent.Final.class));
        }
    }
}
