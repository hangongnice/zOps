package com.aiops.agent;

import com.aiops.agent.tool.ExecCommandTool;
import com.aiops.agent.tool.ExecOnMultipleHostsTool;
import com.aiops.agent.tool.ListHostsTool;
import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.agent.tool.WebSearchTool;
import com.aiops.config.AppProperties;
import com.aiops.llm.LlmClient;
import com.aiops.llm.LlmConfigService;
import com.aiops.llm.OpenAiCompatibleClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ToolCall 事件里的 readOnly 标志必须反映命令的真面目。
 *
 * <p>前端靠它给每条工具调用标「只读/写操作」。免审批执行的那条分支原来把它写死成 true，
 * 于是自动模式下已经真的落到机器上的写操作被显示成只读 —— 用户以为没动过机器。
 *
 * <p>语义：true = 只读，false = 写操作（普通写和危险档都算写）。
 */
@ExtendWith(MockitoExtension.class)
class AgentLoopToolCallReadOnlyTest {

    @Mock LlmClient llm;
    @Mock LlmConfigService llmConfig;
    @Mock OpenAiCompatibleClient rawClient;
    @Mock ListHostsTool listHostsTool;
    @Mock ExecCommandTool execTool;
    @Mock ExecOnMultipleHostsTool multiExecTool;
    @Mock com.aiops.llm.LlmReviewer reviewer;

    private final ObjectMapper mapper = new ObjectMapper();
    private final AppProperties.Llm props = new AppProperties.Llm();
    private AgentLoop loop;

    @BeforeEach
    void setUp() {
        loop = new AgentLoop(llm, props, llmConfig, mapper, rawClient,
            listHostsTool, execTool, multiExecTool, new WebSearchTool(llmConfig, mapper),
            new AppProperties.Agent(), reviewer);
        lenient().when(llmConfig.model()).thenReturn("test-model");
        lenient().when(llmConfig.contextWindow()).thenReturn(128000);
        stubTool(listHostsTool, "list_hosts");
        stubTool(execTool, "exec_command");
        stubTool(multiExecTool, "exec_on_multiple_hosts");
    }

    private void stubTool(com.aiops.agent.tool.AgentTool t, String name) {
        lenient().when(t.name()).thenReturn(name);
        lenient().when(t.description()).thenReturn(name + " 的说明");
        lenient().when(t.parameters()).thenReturn(Map.of());
        lenient().when(t.requiredParams()).thenReturn(List.of());
    }

    private ObjectNode finalAnswer(String text) {
        ObjectNode root = mapper.createObjectNode();
        ObjectNode choice = root.putArray("choices").addObject();
        choice.put("finish_reason", "stop");
        choice.putObject("message").put("content", text);
        return root;
    }

    private ObjectNode toolCall(String callId, String command) {
        ObjectNode root = mapper.createObjectNode();
        ObjectNode choice = root.putArray("choices").addObject();
        choice.put("finish_reason", "tool_calls");
        ObjectNode msg = choice.putObject("message");
        msg.putNull("content");
        ArrayNode tcs = msg.putArray("tool_calls");
        ObjectNode tc = tcs.addObject();
        tc.put("id", callId);
        ObjectNode fn = tc.putObject("function");
        fn.put("name", "exec_command");
        fn.put("arguments", "{\"command\":\"" + command + "\",\"purpose\":\"处理\"}");
        return root;
    }

    private List<AgentLoop.Msg> historyWith(String userMsg) {
        List<AgentLoop.Msg> h = new ArrayList<>();
        h.add(new AgentLoop.Msg("user", userMsg));
        return h;
    }

    private AgentLoop.ApprovalHandler approveEverything() {
        return (callId, hostId, hostName, command, reason, purpose) -> true;
    }

    private AgentEvent.ToolCall firstToolCall(List<AgentEvent> events) {
        for (AgentEvent e : events) {
            if (e instanceof AgentEvent.ToolCall t) return t;
        }
        return null;
    }

    /**
     * 取「执行完之后」那条 ToolCall。
     *
     * <p>现在每条命令会发两条：开跑前一条 pending（readOnly 还没判定，只用来让界面
     * 立刻画出"执行中"的卡片）、执行完一条带真实判定。断言 readOnly 必须看后者。
     */
    private AgentEvent.ToolCall finalToolCall(List<AgentEvent> events) {
        AgentEvent.ToolCall found = null;
        for (AgentEvent e : events) {
            if (e instanceof AgentEvent.ToolCall t && !t.isPending()) {
                found = t;
            }
        }
        return found;
    }

    private boolean hasPendingToolCall(List<AgentEvent> events, String callId) {
        for (AgentEvent e : events) {
            if (e instanceof AgentEvent.ToolCall t
                && t.isPending() && callId.equals(t.getCallId())) {
                return true;
            }
        }
        return false;
    }

    private AgentEvent.Report firstReport(List<AgentEvent> events) {
        for (AgentEvent e : events) {
            if (e instanceof AgentEvent.Report r) return r;
        }
        return null;
    }

    // ==================== 免审批执行的写操作 ====================

    @Test
    void failedOrUncertainWriteStopsRemainingToolsAndTheNextModelRound() {
        for (Integer code : new Integer[]{1, null}) {
            org.mockito.Mockito.reset(execTool, rawClient);
            stubTool(execTool, "exec_command");
            ObjectNode response = toolCall("failed", "systemctl restart nginx");
            ArrayNode calls = (ArrayNode) response.path("choices").path(0).path("message").path("tool_calls");
            ObjectNode second = calls.addObject(); second.put("id", "must-not-run");
            second.putObject("function").put("name", "exec_command").put("arguments", "{\"command\":\"systemctl restart mysql\"}");
            when(rawClient.postStream(anyString(), any(), any(), any())).thenReturn(response);
            when(execTool.run(any(), any())).thenReturn(new ExecCommandTool.Result(false, false, null, code, "", "failed", 1, code == null ? "timeout" : null).asWrite());
            List<AgentEvent> events = new ArrayList<>();
            List<AgentLoop.Msg> history = historyWith("重启测试服务");
            String text = loop.run(history, new ToolContext("tester", 1L, null, TaskMode.DEPLOY), events::add, null);
            assertTrue(text.contains("本轮变更已停止"));
            if (code == null) assertTrue(text.contains("结果未确认"));
            verify(execTool, times(1)).run(any(), any());
            verify(rawClient, times(1)).postStream(anyString(), any(), any(), any());
            assertEquals(1, history.stream().filter(message -> "tool".equals(message.role) && "failed".equals(message.toolCallId)).count());
            assertTrue(events.stream().filter(e -> e instanceof AgentEvent.ToolResult).map(e -> (AgentEvent.ToolResult) e).anyMatch(e -> "must-not-run".equals(e.getCallId()) && !e.isOk()));
        }
    }

    @Test
    void failedVmStartExplainsActualNetworkBlockerWithoutRetrying() {
        var failure = new ExecCommandTool.Result(false, false, null, 1, "",
            "error: Requested operation is not valid: network 'demo-lan' is not active", 18, null).asWrite();
        String answer = ToolExecutionDispatcher.stopAfterFailedWrite("virsh start demo-vm", failure);
        assertTrue(answer.contains("退出码 1"));
        assertTrue(answer.contains("virsh domiflist demo-vm"));
        assertTrue(answer.contains("virsh net-info demo-lan"));
        assertTrue(answer.contains("virsh domstate demo-vm --reason"));
        assertFalse(answer.contains("virsh net-start"));

        var unknown = new ExecCommandTool.Result(false, false, null, null, "",
            "network 'demo-lan' is not active", 20, "连接超时").asWrite();
        assertFalse(ToolExecutionDispatcher.stopAfterFailedWrite("virsh start demo-vm", unknown).contains("本次开机被"));
    }

    @Test
    void failedApprovedWriteAlsoStopsBeforeAnotherModelCall() {
        when(rawClient.postStream(anyString(), any(), any(), any())).thenReturn(toolCall("c1", "systemctl restart nginx"));
        when(execTool.run(any(), any())).thenReturn(new ExecCommandTool.Result(true, false, "needs approval", null, "", "", 0, null));
        when(execTool.runApproved(any(), any(), anyString())).thenReturn(new ExecCommandTool.Result(false, false, null, 2, "", "failed", 1, null).asWrite());
        String text = loop.run(historyWith("重启测试服务"), new ToolContext("tester", 1L, null, TaskMode.DEPLOY), event -> {}, approveEverything());
        assertTrue(text.contains("本轮变更已停止"));
        verify(rawClient, times(1)).postStream(anyString(), any(), any(), any());
    }

    /**
     * 自动/全自动模式下写操作不经审批直接执行 —— 这条分支原来把 readOnly 写死成 true，
     * 前端会把「已经真的执行了的写操作」显示成只读。
     */
    @Test
    void autoExecutedWriteCommand_toolCallIsMarkedAsWrite() {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(toolCall("c1", "systemctl restart nginx"))
            .thenReturn(finalAnswer("已重启。\n\n---REPORT---\n严重度: high\n根因: 服务挂了\n"
                + "证据: Active: failed\n修复命令: systemctl restart nginx\n复查: 需要\n---END---"));

        // 护栏判定为写操作并已执行（asWrite 标记执行点会改机器状态）
        when(execTool.run(any(), any())).thenReturn(new ExecCommandTool.Result(
            false, false, null, 0, "Active: active", "", 60, null).asWrite());

        List<AgentEvent> events = new ArrayList<>();
        loop.run(historyWith("帮我重启 nginx"), new ToolContext("admin", 1L),
            events::add, approveEverything());

        AgentEvent.ToolCall call = finalToolCall(events);
        assertNotNull(call, "应发出 ToolCall 事件");
        assertTrue(hasPendingToolCall(events, "c1"),
            "命令开跑前应先发一条 pending 的 ToolCall，界面才能立刻画出「执行中」的卡片");
        assertFalse(call.isReadOnly(),
            "已经真的执行了的写操作不能标成只读（前端会显示成只读）");

        // 行为不变：这条写命令确实执行了，没有被这次改动拦下
        verify(execTool, times(1)).run(any(), any());
        verify(execTool, never()).runApproved(any(), any(), anyString());
        AgentEvent.Report report = firstReport(events);
        assertNotNull(report, "应发出结论事件");
        assertTrue(report.isFixExecuted(), "确实执行了写操作，结论卡应标记「已执行修复」");
    }

    /** 危险档（删除类）同样是写操作，不能标成只读。 */
    @Test
    void autoExecutedDangerousCommand_toolCallIsMarkedAsWrite() {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(toolCall("c1", "rm -rf /var/log/app"))
            .thenReturn(finalAnswer("清理完成"));

        when(execTool.run(any(), any())).thenReturn(new ExecCommandTool.Result(
            false, false, null, 0, "", "", 20, null).asWrite());

        List<AgentEvent> events = new ArrayList<>();
        loop.run(historyWith("清理日志"), new ToolContext("admin", 1L),
            events::add, approveEverything());

        AgentEvent.ToolCall call = finalToolCall(events);
        assertNotNull(call, "应发出 ToolCall 事件");
        assertFalse(call.isReadOnly(), "危险档也是写操作");
        verify(execTool, times(1)).run(any(), any());
    }

    /**
     * 卡片必须**先于**命令执行上屏。
     *
     * <p>慢命令（`timeoutSeconds` 最长 300 秒）期间界面只有一个转圈，用户不知道
     * 在跑哪一条。所以 ToolCall 要在 execTool.run 之前发，执行完再补真实判定。
     */
    @Test
    void toolCallIsEmittedBeforeTheCommandRuns() {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(toolCall("c1", "du -sh /var/log"))
            .thenReturn(finalAnswer("查完了"));

        List<AgentEvent> events = new ArrayList<>();
        when(execTool.run(any(), any())).thenAnswer(invocation -> {
            assertTrue(hasPendingToolCall(events, "c1"),
                "命令开始执行的那一刻，pending 的 ToolCall 必须已经在事件流里");
            return new ExecCommandTool.Result(false, false, null, 0, "1.2G", "", 30, null);
        });

        loop.run(historyWith("看看日志多大"), new ToolContext("admin", 1L),
            events::add, approveEverything());

        verify(execTool, times(1)).run(any(), any());
    }

    // ==================== 只读命令 ====================

    @Test
    void readOnlyCommand_toolCallIsMarkedAsReadOnly() {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(toolCall("c1", "df -h"))
            .thenReturn(finalAnswer("磁盘正常"));

        when(execTool.run(any(), any())).thenReturn(new ExecCommandTool.Result(
            false, false, null, 0, "Filesystem Use%", "", 30, null));

        List<AgentEvent> events = new ArrayList<>();
        loop.run(historyWith("看看磁盘"), new ToolContext("admin", 1L),
            events::add, approveEverything());

        AgentEvent.ToolCall call = firstToolCall(events);
        assertNotNull(call, "应发出 ToolCall 事件");
        assertTrue(call.isReadOnly(), "只读命令应标成只读");
        assertEquals("df -h", call.getCommand());
    }

    // ==================== 专家团补查：确实只读 ====================

    /**
     * 专家团补查用的是 DIAGNOSE + 会诊只读上下文，护栏会把写操作直接硬拒，
     * 所以这条路径上的 readOnly=true 是成立的。
     */
    @Test
    void panelRecheck_toolCallIsReadOnlyAndContextForbidsWrite() {
        when(execTool.run(any(), any())).thenAnswer(inv -> {
            ToolContext ctx = inv.getArgument(1);
            assertEquals(TaskMode.DIAGNOSE, ctx.taskMode(),
                "补查必须走排查模式，写操作在护栏层被硬拒");
            assertTrue(ctx.consultationOnly(), "补查是只读会诊");
            return new ExecCommandTool.Result(false, false, null, 0, "ok", "", 10, null);
        });

        List<AgentEvent> events = new ArrayList<>();
        loop.runReadOnly("df -h", 7L, new ToolContext("alice", 7L), events::add);

        AgentEvent.ToolCall call = firstToolCall(events);
        assertNotNull(call, "应发出 ToolCall 事件");
        assertTrue(call.isReadOnly(), "专家团补查只执行只读命令");
    }
}
