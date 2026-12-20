package com.aiops.agent;

import com.aiops.agent.tool.AgentTool;
import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.agent.tool.ExecCommandTool;
import com.aiops.agent.tool.ExecOnMultipleHostsTool;
import com.aiops.agent.tool.ListHostsTool;
import com.aiops.agent.tool.WebSearchTool;
import com.aiops.config.AppProperties;
import com.aiops.llm.LlmClient;
import com.aiops.llm.LlmConfigService;
import com.aiops.llm.LlmReviewer;
import com.aiops.llm.OpenAiCompatibleClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 停止必须作用于本轮尚未开始的操作，并留下可继续对话的完整工具历史。 */
@ExtendWith(MockitoExtension.class)
class AgentLoopCancellationTest {
    @Mock LlmClient llm;
    @Mock LlmConfigService config;
    @Mock OpenAiCompatibleClient raw;
    @Mock ListHostsTool hosts;
    @Mock ExecCommandTool exec;
    @Mock ExecOnMultipleHostsTool multi;
    @Mock WebSearchTool search;
    @Mock LlmReviewer reviewer;
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private AgentLoop loop;

    @BeforeEach
    void setUp() {
        lenient().when(config.model()).thenReturn("test-model");
        lenient().when(config.contextWindow()).thenReturn(128000);
        tool(hosts, "list_hosts");
        tool(exec, "exec_command");
        tool(multi, "exec_on_multiple_hosts");
        loop = new AgentLoop(llm, new AppProperties.Llm(), config, mapper, raw,
            hosts, exec, multi, search, new AppProperties.Agent(), reviewer);
    }

    private void tool(AgentTool tool, String name) {
        lenient().when(tool.name()).thenReturn(name);
        lenient().when(tool.description()).thenReturn(name);
        lenient().when(tool.parameters()).thenReturn(Map.of());
        lenient().when(tool.requiredParams()).thenReturn(List.of());
    }

    private ObjectNode calls(String... names) {
        ObjectNode response = mapper.createObjectNode();
        ObjectNode choice = response.putArray("choices").addObject();
        choice.put("finish_reason", "tool_calls");
        ObjectNode message = choice.putObject("message");
        message.putNull("content");
        var calls = message.putArray("tool_calls");
        for (int i = 0; i < names.length; i++) {
            var call = calls.addObject();
            call.put("id", "call-" + i);
            var function = call.putObject("function");
            function.put("name", names[i]);
            function.put("arguments", "{\"command\":\"echo " + i + "\"}");
        }
        return response;
    }

    private List<AgentLoop.Msg> history() {
        return new ArrayList<>(List.of(new AgentLoop.Msg("user", "请检查目标主机")));
    }

    private String run(List<AgentLoop.Msg> history, AgentLoop.ApprovalHandler approval,
                       AgentLoop.RoundListener persisted) {
        return loop.run(history, new ToolContext("alice", 1L, null, TaskMode.DEPLOY),
            e -> {}, approval, persisted, cancelled::get, null);
    }

    private void assertCompleteToolHistory(List<AgentLoop.Msg> history) {
        assertEquals(1, history.stream().filter(m -> "assistant".equals(m.role)
            && m.toolCallsJson != null).count());
        assertEquals(List.of("call-0", "call-1"), history.stream()
            .filter(m -> "tool".equals(m.role)).map(m -> m.toolCallId).toList());
    }

    @Test
    void cancellationWhileModelIsReturningSkipsEveryToolAndPersistsResponses() {
        when(raw.postStream(anyString(), any(), any(), any())).thenAnswer(inv -> {
            cancelled.set(true);
            return calls("exec_command", "exec_command");
        });
        var history = history();
        AtomicInteger persistedTools = new AtomicInteger();

        String answer = run(history, null, (saved, from) -> persistedTools.set((int) saved.stream()
            .skip(from).filter(m -> "tool".equals(m.role)).count()));

        assertTrue(answer.contains("停下来"));
        verify(exec, never()).run(anyMap(), any());
        assertCompleteToolHistory(history);
        assertEquals(2, persistedTools.get());
        assertTrue(history.stream().filter(m -> "tool".equals(m.role))
            .allMatch(m -> m.content.contains("未执行")));
    }

    @Test
    void cancellationDuringFirstCommandPreventsTheNextCommandInTheSameRound() {
        when(raw.postStream(anyString(), any(), any(), any()))
            .thenReturn(calls("exec_command", "exec_command"));
        when(exec.run(anyMap(), any())).thenAnswer(inv -> {
            cancelled.set(true);
            return new ExecCommandTool.Result(false, false, null, 0, "first result", "", 1, null);
        });
        var history = history();

        run(history, null, null);

        verify(exec, times(1)).run(anyMap(), any());
        assertCompleteToolHistory(history);
        var results = history.stream().filter(m -> "tool".equals(m.role)).toList();
        assertTrue(results.get(0).content.contains("first result"));
        assertTrue(results.get(1).content.contains("未执行"));
        verify(raw, times(1)).postStream(anyString(), any(), any(), any());
    }

    @Test
    void approvalArrivingAfterCancellationDoesNotExecuteTheApprovedCommand() {
        when(raw.postStream(anyString(), any(), any(), any()))
            .thenReturn(calls("exec_command", "exec_command"));
        when(exec.run(anyMap(), any())).thenReturn(
            new ExecCommandTool.Result(true, false, "requires approval", null, "", "", 0, null));
        var history = history();

        run(history, (a, b, c, d, e, f) -> { cancelled.set(true); return true; }, null);

        verify(exec, never()).runApproved(anyMap(), any(), anyString());
        assertCompleteToolHistory(history);
    }

    @Test
    void cancellationDuringReviewerDoesNotStartTheCommand() {
        when(raw.postStream(anyString(), any(), any(), any()))
            .thenReturn(calls("exec_command", "exec_command"));
        when(reviewer.reviewIfRequired(anyString(), anyString(), anyString(), anyString(), any()))
            .thenAnswer(inv -> {
                cancelled.set(true);
                return new LlmReviewer.Verdict(LlmReviewer.Risk.LOW, true, "");
            });
        var history = history();

        run(history, null, null);

        verify(exec, never()).run(anyMap(), any());
        assertCompleteToolHistory(history);
    }

    @Test
    void cancellationFromAToolEventPreventsStartingThatTool() {
        when(raw.postStream(anyString(), any(), any(), any()))
            .thenReturn(calls("list_hosts", "exec_command"));
        var history = history();

        loop.run(history, new ToolContext("alice", 1L), e -> {
            if (e instanceof AgentEvent.ToolCall) cancelled.set(true);
        }, null, null, cancelled::get, null);

        verify(hosts, never()).execute(anyMap(), any());
        verify(exec, never()).run(anyMap(), any());
        assertCompleteToolHistory(history);
    }

    @Test
    void cancelledConnectionFailureDoesNotRetryAndFinishesNormally() {
        when(raw.postStream(anyString(), any(), any(), any())).thenAnswer(inv -> {
            cancelled.set(true);
            throw new LlmClient.LlmException(LlmClient.LlmException.Kind.PERMANENT, "调用已取消");
        });

        assertTrue(run(history(), null, null).contains("停下来"));

        verify(raw, times(1)).postStream(anyString(), any(), any(), any());
        verify(exec, never()).run(anyMap(), any());
    }

    @Test
    void subagentRoundLimitStillAppliesWhenParentRoundsAreUnlimited() {
        when(raw.postStream(anyString(), any(), any(), any()))
            .thenReturn(calls("exec_command"));
        when(exec.run(anyMap(), any())).thenReturn(
            new ExecCommandTool.Result(false, false, null, 0, "ok", "", 1, null));

        String answer = loop.run(history(), new ToolContext("alice", 1L).asSubagent("日志", 2),
            e -> {}, null);

        assertTrue(answer.contains("上限（2 轮）"));
        verify(raw, times(2)).postStream(anyString(), any(), any(), any());
    }

    @Test
    void inheritedCancellationIsPreservedWithoutAnExplicitRunArgument() {
        ToolContext subagent = new ToolContext("alice", 1L).withCancellation(cancelled::get)
            .asSubagent("日志", 2).withEmitter(e -> {}).withApprover(null);
        cancelled.set(true);

        String answer = loop.run(history(), subagent, e -> {}, null);

        assertTrue(answer.contains("停下来"));
        verify(raw, never()).postStream(anyString(), any(), any(), any());
    }
}
