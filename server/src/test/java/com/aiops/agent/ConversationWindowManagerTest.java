package com.aiops.agent;

import com.aiops.agent.AgentLoop.Msg;
import com.aiops.agent.tool.AgentTool;
import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.agent.tool.AgentToolRegistry;
import com.aiops.config.AppProperties;
import com.aiops.llm.LlmConfigService;
import com.aiops.llm.OpenAiCompatibleClient;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ConversationWindowManagerTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final LlmConfigService config = mock(LlmConfigService.class);
    private final AppProperties.Llm llmProps = new AppProperties.Llm();

    private ConversationWindowManager window() {
        llmProps.setContextWindow(0);
        return new ConversationWindowManager(llmProps, config, mapper);
    }

    private List<Msg> history(int nonSystemMessages) {
        List<Msg> result = new ArrayList<>();
        result.add(new Msg("system", "rules"));
        for (int i = 0; i < nonSystemMessages; i++) result.add(new Msg("user", "message-" + i));
        return result;
    }

    @Test void sixtyMessageBoundaryPreservesSystemAndNewestMessages() {
        var window = window();
        var history = history(59);
        var before = List.copyOf(history);
        window.trimHistory(history, 60);
        assertEquals(before, history);
        history.add(new Msg("user", "newest"));
        window.trimHistory(history, 60);
        assertEquals(60, history.size());
        assertEquals("system", history.getFirst().role);
        assertEquals("message-1", history.get(1).content);
        assertEquals("newest", history.getLast().content);
    }

    @Test void zeroMessageAndTokenLimitsLeaveHistoryUnlimited() {
        var history = history(100);
        var before = List.copyOf(history);
        window().trimHistory(history, 0);
        ConversationWindowManager.trimByTokens(history, 0);
        assertEquals(before, history);
    }

    @Test void tokenBudgetTrimsOldMessagesAndKeepsNewest() {
        var history = history(0);
        for (int i = 0; i < 10; i++) history.add(new Msg("user", i + "字".repeat(3000)));
        ConversationWindowManager.trimByTokens(history, 5000);
        assertTrue(history.size() < 11);
        assertEquals("system", history.getFirst().role);
        assertTrue(history.getLast().content.startsWith("9"));
        assertTrue(history.stream().skip(1).mapToInt(TokenEstimator::estimateMessage).sum() <= 5000);
    }

    @Test void tokenTrimKeepsWholeToolGroupEvenWhenItExceedsBudget() {
        var history = history(1);
        Msg call = new Msg("assistant", null);
        call.toolCallsJson = "[{\"id\":\"a\"},{\"id\":\"b\"}]";
        history.addAll(List.of(call, Msg.tool("a", "first"), Msg.tool("b", "second")));
        ConversationWindowManager.trimByTokens(history, 1);
        assertEquals(List.of("system", "assistant", "tool", "tool"),
            history.stream().map(m -> m.role).toList());
        assertSame(call, history.get(1));
    }

    @Test void countTrimDropsWholeOrphanGroupAtBoundary() {
        var history = history(1);
        Msg call = new Msg("assistant", null);
        call.toolCallsJson = "[{\"id\":\"a\"}]";
        history.addAll(List.of(call, Msg.tool("a", "result"), new Msg("user", "next")));
        window().trimHistory(history, 3);
        assertEquals(List.of("system", "user"), history.stream().map(m -> m.role).toList());
        assertEquals("next", history.getLast().content);
    }

    @Test void configuredTokenBudgetAppliesWhenMessageCountIsUnlimited() {
        llmProps.setContextWindow(20000); // minimum history budget: 4000 tokens
        var window = new ConversationWindowManager(llmProps, config, mapper);
        var history = history(0);
        for (int i = 0; i < 10; i++) history.add(new Msg("user", "字".repeat(2000)));
        window.trimHistory(history, 0);
        assertTrue(history.size() < 11);
        assertTrue(history.stream().skip(1).mapToInt(TokenEstimator::estimateMessage).sum() <= 4000);
    }

    @Test void reasoningBackfillAndSerializationPreserveExistingThinking() {
        when(config.model()).thenReturn("deepseek-reasoner");
        var history = history(1);
        Msg missing = new Msg("assistant", "answer");
        Msg existing = new Msg("assistant", "previous");
        existing.reasoningContent = "original reasoning";
        history.addAll(List.of(missing, existing));
        ObjectNode payload = window().buildModelPayload(history, Map.of());
        assertEquals(AgentLoop.REASONING_PLACEHOLDER,
            payload.path("messages").path(2).path("reasoning_content").asText());
        assertNull(missing.reasoningContent); // serialization does not mutate transcript
        assertTrue(ConversationWindowManager.backfillReasoning(history));
        assertEquals(AgentLoop.REASONING_PLACEHOLDER, missing.reasoningContent);
        assertEquals("original reasoning", existing.reasoningContent);
        assertNull(history.getFirst().reasoningContent);
        assertFalse(ConversationWindowManager.backfillReasoning(history));
    }

    @Test void budgetNoticeIsInjectedOnceIntoLatestToolResult() {
        var history = history(1);
        assertFalse(ConversationWindowManager.injectControlNotice(history, AgentLoop.BUDGET_WRAPUP_NOTICE));
        Msg first = Msg.tool("a", "first");
        Msg latest = Msg.tool("b", "latest");
        history.addAll(List.of(first, latest, new Msg("user", "continue")));
        assertTrue(ConversationWindowManager.injectControlNotice(history, AgentLoop.BUDGET_WRAPUP_NOTICE));
        assertFalse(ConversationWindowManager.injectControlNotice(history, AgentLoop.BUDGET_WRAPUP_NOTICE));
        assertEquals("first", first.content);
        assertEquals("latest\n\n" + AgentLoop.BUDGET_WRAPUP_NOTICE, latest.content);
        assertEquals(5, history.size());
    }

    @Test void zeroMaxRoundsRunsPastSixtyRoundsWithBoundedHistory() {
        when(config.model()).thenReturn("test-model");
        var window = window();
        var props = new AppProperties.Agent();
        props.setMaxRounds(0);
        props.setMaxHistoryMessages(60);
        var raw = mock(OpenAiCompatibleClient.class);
        var dispatcher = new ToolExecutionDispatcher(mapper, props, null, null);
        var orchestrator = new AgentLoopOrchestrator(props, mapper, raw, window, dispatcher);
        var registry = AgentToolRegistry.of(config, List.of(new AgentTool() {
            public String name() { return "tick"; }
            public String description() { return "tick"; }
            public Map<String, Object> parameters() { return Map.of(); }
            public List<String> requiredParams() { return List.of(); }
            public boolean readOnly() { return true; }
            public String guardKey(Map<String, Object> args) { return args.toString(); }
            public String execute(Map<String, Object> args, ToolContext ctx) { return "ok"; }
        }));
        AtomicInteger rounds = new AtomicInteger();
        when(raw.postStream(anyString(), any(), any(), any())).thenAnswer(inv -> {
            ObjectNode payload = inv.getArgument(1);
            assertTrue(payload.path("messages").size() <= 60);
            int round = rounds.incrementAndGet();
            ObjectNode response = mapper.createObjectNode();
            var choice = response.putArray("choices").addObject();
            var message = choice.putObject("message");
            if (round <= 65) {
                choice.put("finish_reason", "tool_calls");
                var call = message.putArray("tool_calls").addObject();
                call.put("id", "call-" + round);
                var function = call.putObject("function");
                function.put("name", "tick");
                function.put("arguments", "{\"round\":" + round + "}");
            } else message.put("content", "done");
            return response;
        });
        var loop = new AgentLoop(orchestrator, window, dispatcher, registry);
        assertEquals("done", loop.run(history(1), new ToolContext("alice", 1L), e -> {}, null));
        assertEquals(66, rounds.get());
    }
}
