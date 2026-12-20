package com.aiops.agent;
import com.aiops.llm.LlmClient.LlmException;

import com.aiops.agent.tool.ExecCommandTool;
import com.aiops.agent.tool.ExecOnMultipleHostsTool;
import com.aiops.agent.tool.ListHostsTool;
import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.agent.tool.WebSearchTool;
import com.aiops.config.AppProperties;
import com.aiops.llm.LlmClient;
import com.aiops.llm.LlmConfigService;
import com.aiops.llm.OpenAiCompatibleClient;
import com.aiops.llm.OpenAiCompatibleClient.StreamChunkAssembler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 流式接线：模型边生成边推，界面上文字才会一点点长出来。
 *
 * <p>这里不测 HTTP 解析（那在 {@code OpenAiCompatibleClientStreamTest} 里对着真服务测过了），
 * 只测 AgentLoop 这一层的接线：分片有没有变成事件、该吞的有没有吞、重试会不会说两遍。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AgentLoopStreamingTest {

    @Mock LlmClient llm;
    @Mock LlmConfigService llmConfig;
    @Mock OpenAiCompatibleClient rawClient;
    @Mock ListHostsTool listHostsTool;
    @Mock ExecCommandTool execTool;
    @Mock ExecOnMultipleHostsTool multiExecTool;
    @Mock com.aiops.llm.LlmReviewer reviewer;

    private final ObjectMapper mapper = new ObjectMapper();
    private AgentLoop loop;

    @BeforeEach
    void setUp() {
        loop = new AgentLoop(llm, new AppProperties.Llm(), llmConfig, mapper, rawClient,
            listHostsTool, execTool, multiExecTool, new WebSearchTool(llmConfig, mapper),
            new AppProperties.Agent(), reviewer);
        lenient().when(llmConfig.model()).thenReturn("test-model");
        lenient().when(llmConfig.contextWindow()).thenReturn(128000);
        stubTool(listHostsTool, "list_hosts");
        stubTool(execTool, "exec_command");
        stubTool(multiExecTool, "exec_on_multiple_hosts");
    }

    /** AgentLoop.tools() 用 Map.of 收集工具元信息，name()/parameters() 返回 null 会直接 NPE。 */
    private void stubTool(com.aiops.agent.tool.AgentTool t, String name) {
        lenient().when(t.name()).thenReturn(name);
        lenient().when(t.description()).thenReturn(name + " 的说明");
        lenient().when(t.parameters()).thenReturn(java.util.Map.of());
        lenient().when(t.requiredParams()).thenReturn(java.util.List.of());
    }

    /** 模型的完整响应（非流式时代才有的一整块）。 */
    private ObjectNode response(String content) {
        ObjectNode root = mapper.createObjectNode();
        ObjectNode choice = root.putArray("choices").addObject();
        choice.put("finish_reason", "stop");
        choice.putObject("message").put("content", content);
        return root;
    }

    /** 让 postStream 按顺序吐出分片，返回整块响应。 */
    private void stream(ObjectNode full, StreamChunkAssembler.Delta... deltas) {
        when(rawClient.postStream(anyString(), any(), any(), any())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            Consumer<StreamChunkAssembler.Delta> sink = inv.getArgument(3);
            for (StreamChunkAssembler.Delta d : deltas) {
                sink.accept(d);
            }
            return full;
        });
    }

    private static StreamChunkAssembler.Delta text(String s) {
        return new StreamChunkAssembler.Delta(s, "");
    }

    private static StreamChunkAssembler.Delta think(String s) {
        return new StreamChunkAssembler.Delta("", s);
    }

    private List<AgentLoop.Msg> history() {
        List<AgentLoop.Msg> h = new ArrayList<>();
        h.add(new AgentLoop.Msg("user", "磁盘满了吗"));
        return h;
    }

    private AgentLoop.ApprovalHandler approve() {
        return (callId, hostId, hostName, command, reason, purpose) -> true;
    }

    private String collect(List<AgentEvent> events, Class<?> type) {
        StringBuilder sb = new StringBuilder();
        for (AgentEvent e : events) {
            if (type.isInstance(e)) {
                sb.append(switch (e) {
                    case AgentEvent.AssistantText t -> t.getText();
                    case AgentEvent.Reasoning r -> r.getText();
                    default -> "";
                });
            }
        }
        return sb.toString();
    }

    @Test
    void 正文分片逐片变成事件_不是等齐了一次给() {
        stream(response("磁盘已用98%"),
            text("磁盘"), text("已用"), text("98%"));

        List<AgentEvent> events = new ArrayList<>();
        loop.run(history(), new ToolContext("admin", 1L), events::add, approve());

        long aiEvents = events.stream().filter(e -> e instanceof AgentEvent.AssistantText).count();
        assertEquals(3, aiEvents, "三个分片应产生三条事件，而不是合并成一条");
        assertEquals("磁盘已用98%", collect(events, AgentEvent.AssistantText.class));
    }

    @Test
    void 思考内容走思考事件_与正文分开() {
        stream(response("磁盘满了"), think("先看 df"), think("再看日志"), text("磁盘满了"));

        List<AgentEvent> events = new ArrayList<>();
        loop.run(history(), new ToolContext("admin", 1L), events::add, approve());

        assertEquals("先看 df再看日志", collect(events, AgentEvent.Reasoning.class));
        assertEquals("磁盘满了", collect(events, AgentEvent.AssistantText.class));
    }

    @Test
    void 思考块混在正文里_不会漏给用户看() {
        // MiniMax M3 这种把 <think> 混在 content 里的渠道
        stream(response("<think>先想一下</think>磁盘满了"),
            text("磁盘"), text("<thi"), text("nk>先想一下</thin"), text("k>"), text("磁盘满了"));

        List<AgentEvent> events = new ArrayList<>();
        loop.run(history(), new ToolContext("admin", 1L), events::add, approve());

        String shown = collect(events, AgentEvent.AssistantText.class);
        assertEquals("磁盘磁盘满了", shown);
        assertTrue(!shown.contains("think"), "思考标记不该出现在正文里：" + shown);
    }

    @Test
    void 结论块不会被当正文推_否则内部字段名会划过屏幕() {
        stream(response("故障已定位。\n---REPORT---\nROOT-CAUSE: 磁盘满\n---END---"),
            text("故障已定位。"), text("---REP"), text("ORT---ROOT-CAUSE: 磁盘满---EN"),
            text("D---"));

        List<AgentEvent> events = new ArrayList<>();
        loop.run(history(), new ToolContext("admin", 1L), events::add, approve());

        String shown = collect(events, AgentEvent.AssistantText.class);
        assertEquals("故障已定位。", shown);
        assertTrue(events.stream().anyMatch(e -> e instanceof AgentEvent.Report),
            "结论块应转成结论事件交给前端渲染成结论卡");
    }

    @Test
    void 已经推过内容后失败_不重试_否则界面上同一段话会说两遍() {
        AtomicBoolean first = new AtomicBoolean(true);
        AtomicInteger calls = new AtomicInteger();
        when(rawClient.postStream(anyString(), any(), any(), any())).thenAnswer(inv -> {
            calls.incrementAndGet();
            @SuppressWarnings("unchecked")
            Consumer<StreamChunkAssembler.Delta> sink = inv.getArgument(3);
            if (first.getAndSet(false)) {
                sink.accept(text("已经说了一半"));
                throw new LlmException(LlmException.Kind.TRANSIENT, "连接被重置");
            }
            return response("完整的回答");
        });

        List<AgentEvent> events = new ArrayList<>();
        assertThrows(LlmException.class, () ->
            loop.run(history(), new ToolContext("admin", 1L), events::add, approve()));

        assertEquals(1, calls.get(), "已推内容后不应重试");
    }

    @Test
    void 还没推内容就失败_照常重试() {
        AtomicBoolean first = new AtomicBoolean(true);
        AtomicInteger calls = new AtomicInteger();
        when(rawClient.postStream(anyString(), any(), any(), any())).thenAnswer(inv -> {
            calls.incrementAndGet();
            if (first.getAndSet(false)) {
                // 429/5xx 这类瞬时错误：不该被当成「渠道不支持流式」而降级
                throw new LlmException(LlmException.Kind.TRANSIENT, "网络异常", 503, null);
            }
            @SuppressWarnings("unchecked")
            Consumer<StreamChunkAssembler.Delta> sink = inv.getArgument(3);
            sink.accept(text("好了"));
            return response("好了");
        });

        List<AgentEvent> events = new ArrayList<>();
        loop.run(history(), new ToolContext("admin", 1L), events::add, approve());

        assertEquals(2, calls.get());
        verify(rawClient, never()).postJson(anyString(), anyString());
    }

    @Test
    void 渠道不支持流式_退回一次性调用_排查功能不能因此挂掉() {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenThrow(new LlmException(LlmException.Kind.PERMANENT,
                "stream is not supported by this endpoint", 400, null));
        when(rawClient.postJson(anyString(), anyString())).thenReturn(response("退回来的回答"));

        List<AgentEvent> events = new ArrayList<>();
        String answer = loop.run(history(), new ToolContext("admin", 1L), events::add, approve());

        assertEquals("退回来的回答", answer);
        verify(rawClient, times(1)).postJson(anyString(), anyString());
    }

    @Test
    void 额度耗尽这类永久错误_不降级也不重试_直接抛() {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenThrow(new LlmException(LlmException.Kind.PERMANENT, "额度耗尽", 401, null));

        assertThrows(LlmException.class, () ->
            loop.run(history(), new ToolContext("admin", 1L), e -> { }, approve()));

        verify(rawClient, never()).postJson(anyString(), anyString());
    }

    @Test
    void 用户叫停_流式读取中途就把取消标志传下去() {
        AtomicBoolean captured = new AtomicBoolean(false);
        when(rawClient.postStream(anyString(), any(), any(), any())).thenAnswer(inv -> {
            java.util.function.BooleanSupplier flag = inv.getArgument(2);
            captured.set(flag != null);
            @SuppressWarnings("unchecked")
            Consumer<StreamChunkAssembler.Delta> sink = inv.getArgument(3);
            sink.accept(text("第一片"));
            return response("说完了");
        });

        List<AgentEvent> events = new ArrayList<>();
        loop.run(history(), new ToolContext("admin", 1L), events::add, approve(),
            null, () -> false);

        assertTrue(captured.get(), "取消标志应透传给流式读取，而不是恒为 null");
    }

    @Test
    void 扣住的尾巴在轮次结束时放行_不会吞掉最后几个字() {
        stream(response("结尾是<"), text("结尾是"), text("<"));

        List<AgentEvent> events = new ArrayList<>();
        loop.run(history(), new ToolContext("admin", 1L), events::add, approve());

        assertEquals("结尾是<", collect(events, AgentEvent.AssistantText.class));
    }
}
