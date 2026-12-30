package com.aiops.agent;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.aiops.llm.LlmClient.LlmException;

import com.aiops.agent.tool.ExecCommandTool;
import com.aiops.agent.tool.ExecOnMultipleHostsTool;
import com.aiops.agent.tool.ListHostsTool;
import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.agent.tool.WebSearchTool;
import com.aiops.config.AppProperties;
import com.aiops.llm.LlmClient;
import com.aiops.llm.LlmConfigService;
import com.aiops.llm.LlmReviewer;
import com.aiops.llm.OpenAiCompatibleClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Agent 循环的体验向行为：
 * <ol>
 *   <li>模型调用的瞬时错误（网络抖动/429/5xx）会重试</li>
 *   <li>用户可以随时叫停</li>
 *   <li>写操作审批通过并执行后，允许再跑一次同一条命令进行复查</li>
 * </ol>
 */
@ExtendWith(MockitoExtension.class)
class AgentLoopTest {

    @Test
    void stoppedBatchOnlyDeduplicatesItsOwnReceipts() {
        var calls = mapper.createArrayNode();
        calls.addObject().put("id", "completed");
        calls.addObject().put("id", "reused");
        var request = new AgentLoop.Msg("assistant", "");
        request.toolCallsJson = calls.toString();
        var history = new ArrayList<>(List.of(AgentLoop.Msg.tool("reused", "old"),
            request, AgentLoop.Msg.tool("completed", "ok")));
        var events = new ArrayList<AgentEvent>();
        ToolExecutionDispatcher.skipToolCalls(history, calls, 0, "已停止", events::add);
        assertEquals(1, events.size());
        assertTrue(((AgentEvent.ToolResult) events.getFirst()).isWithoutCall());
        assertEquals(4, history.size());
        assertEquals("reused", history.getLast().toolCallId);
        assertTrue(history.getLast().content.contains("未执行"));
        events.clear();
        ToolExecutionDispatcher.skipToolCalls(new ArrayList<>(), calls, 0, "已停止", events::add, true);
        assertFalse(((AgentEvent.ToolResult) events.getFirst()).isWithoutCall());
        assertTrue(((AgentEvent.ToolResult) events.getLast()).isWithoutCall());
    }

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
        // 上下文窗口现在走 LlmConfigService（按厂商可配 + 从模型名推断），
        // 不再是 llmProps 里那个写死的值 —— mock 不桩返回 0，会让"窗口大小"断言失败
        lenient().when(llmConfig.contextWindow()).thenReturn(128000);
        // 工具元信息：AgentLoop 每次 run 都会把它们读出来拼进请求体，
        // mock 不打桩的话 name()/parameters() 返回 null 会直接 NPE
        stubTool(listHostsTool, "list_hosts");
        stubTool(execTool, "exec_command");
        stubTool(multiExecTool, "exec_on_multiple_hosts");
    }

    private void stubTool(com.aiops.agent.tool.AgentTool t, String name) {
        lenient().when(t.name()).thenReturn(name);
        lenient().when(t.description()).thenReturn(name + " 的说明");
        lenient().when(t.parameters()).thenReturn(java.util.Map.of());
        lenient().when(t.requiredParams()).thenReturn(java.util.List.of());
    }

    // ------------------ 构造模型响应 ------------------

    /** 模型最终回答，不再要工具 */
    private ObjectNode finalAnswer(String text) {
        ObjectNode root = mapper.createObjectNode();
        ObjectNode choice = root.putArray("choices").addObject();
        choice.put("finish_reason", "stop");
        choice.putObject("message").put("content", text);
        return root;
    }

    /** 模型要求调用 exec_command */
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
        fn.put("arguments", "{\"command\":\"" + command + "\",\"purpose\":\"修复\"}");
        return root;
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "length", "content_filter", "tool_calls"})
    void incompleteBatchNeverExecutesTheFirstTool(String finishReason) {
        var response = toolCall("first", "uptime");
        ((ObjectNode) response.at("/choices/0")).put("finish_reason", finishReason);
        if ("tool_calls".equals(finishReason)) {
            var calls = (ArrayNode) response.at("/choices/0/message/tool_calls");
            calls.addObject().put("id", "second").putObject("function")
                .put("name", "exec_command").put("arguments", "{");
        }
        when(rawClient.postStream(anyString(), any(), any(), any())).thenReturn(response);
        var history = historyWith("排查");
        String answer = loop.run(history, new ToolContext("alice", 1L), e -> {}, null);
        assertTrue(answer.contains("本批工具均未执行"));
        verify(execTool, never()).run(any(), any());
        assertTrue(history.stream().noneMatch(m -> m.toolCallsJson != null));
    }

    private List<AgentLoop.Msg> historyWith(String userMsg) {
        List<AgentLoop.Msg> h = new ArrayList<>();
        h.add(new AgentLoop.Msg("user", userMsg));
        return h;
    }

    private AgentLoop.ApprovalHandler approveEverything() {
        return (callId, hostId, hostName, command, reason, purpose) -> true;
    }

    @Test
    void materialContextOmitsToolSchemasAndRejectsModelAndPanelToolRequests() {
        ToolContext context = new ToolContext("alice", 7L, null, TaskMode.MATERIAL);
        when(rawClient.postStream(anyString(), any(), any(), any())).thenReturn(toolCall("read-1", "uptime"));
        List<AgentEvent> events = new ArrayList<>();
        assertTrue(loop.runReadOnly("uptime", 7L, context, events::add).contains("无法执行"));
        loop.run(historyWith("解读这段日志"), context, events::add, approveEverything());

        var payload = ArgumentCaptor.forClass(ObjectNode.class);
        verify(rawClient).postStream(anyString(), payload.capture(), any(), any());
        assertFalse(payload.getValue().has("tools"));
        assertFalse(payload.getValue().has("tool_choice"));
        assertTrue(events.stream().anyMatch(AgentEvent.Failed.class::isInstance));
        assertFalse(events.stream().anyMatch(e -> e instanceof AgentEvent.ToolCall || e instanceof AgentEvent.ToolResult));
        verify(execTool, never()).run(any(), any());
        verify(execTool, never()).runApproved(any(), any(), anyString());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void missingAuditPreservesSingleReceiptAndStopsTheTurn(int code) {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(toolCall("audit", "systemctl restart nginx"));
        when(execTool.run(any(), any())).thenReturn(new ExecCommandTool.Result(
            true, false, "写操作", null, "", "", 0, null));
        var result = new ExecCommandTool.Result(false, false, null, code, "output", "", 12, null) {
            @Override public boolean isAuditUnconfirmed() { return true; }
        };
        when(execTool.runApproved(any(), any(), anyString())).thenReturn(result.asWrite());
        List<AgentEvent> events = new ArrayList<>();
        var history = historyWith("检查服务");
        String answer = loop.run(history, new ToolContext("admin", 1L), events::add,
            (id, host, name, cmd, reason, purpose) -> true);
        assertTrue(answer.contains("审计未确认"));
        assertEquals(1, events.stream().filter(AgentEvent.ToolResult.class::isInstance).count());
        var receipt = firstEvent(events, AgentEvent.ToolResult.class);
        assertEquals(code, receipt.getExitCode());
        assertEquals(code == 0, receipt.isOk());
        assertEquals("output", receipt.getStdout());
        assertTrue(new tools.jackson.databind.ObjectMapper().valueToTree(receipt).path("auditUnconfirmed").asBoolean());
        assertTrue(history.stream().anyMatch(m -> "tool".equals(m.role) && m.content.contains("审计未确认")));
        verify(execTool).runApproved(any(), any(), anyString());
        verify(rawClient).postStream(anyString(), any(), any(), any());
    }

    @Test
    void approvalTimeoutIsNotAUserDecision() {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(toolCall("timeout", "systemctl restart nginx")).thenReturn(finalAnswer("结束"));
        when(execTool.run(any(), any())).thenReturn(new ExecCommandTool.Result(
            true, false, "写操作", null, "", "", 0, null));
        AgentLoop.ApprovalHandler timeout = new AgentLoop.ApprovalHandler() {
            public boolean request(String id, Long host, String name, String cmd, String reason, String purpose) {
                return false;
            }
            public boolean timedOut() { return true; }
        };
        var history = historyWith("检查服务");
        List<AgentEvent> events = new ArrayList<>();
        loop.run(history, new ToolContext("admin", 1L), events::add, timeout);
        assertTrue(firstEvent(events, AgentEvent.ToolResult.class).getErrorMessage().contains("审批超时"));
        assertTrue(history.stream().anyMatch(m -> "tool".equals(m.role)
            && m.content.contains("审批超时") && !m.content.contains("用户拒绝")));
        verify(execTool, never()).runApproved(any(), any(), anyString());
    }

    @Test
    void rejectedCommandIncludesUserReasonAndActualGuardReasonInModelHistory() {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(toolCall("reject-1", "cp /opt/app/compose.yml /root/qa-backup"))
            .thenReturn(finalAnswer("遵循应用目录范围继续"));
        when(execTool.run(any(), any())).thenReturn(new ExecCommandTool.Result(
            true, false, "目标 /root 属于系统关键路径", null, "", "", 0, null));
        AgentLoop.ApprovalHandler reject = new AgentLoop.ApprovalHandler() {
            public boolean request(String callId, Long hostId, String hostName,
                                   String command, String reason, String purpose) { return false; }
            public String rejectionReason() { return "只在应用目录备份，不写 /root"; }
        };
        List<AgentLoop.Msg> history = historyWith("仅部署测试应用");
        List<AgentEvent> events = new ArrayList<>();
        loop.run(history, new ToolContext("admin", 1L), events::add, reject);
        assertTrue(history.stream().anyMatch(msg -> "tool".equals(msg.role)
            && msg.content != null && msg.content.contains("只在应用目录备份，不写 /root")
            && msg.content.contains("目标 /root 属于系统关键路径")));
        verify(execTool, never()).runApproved(any(), any(), anyString());
    }

    // ==================== 1) 瞬时错误重试 ====================

    @Test
    void kubeEvidenceIsNotResentOnStreamFallbackAfterAccessChanges() {
        var material = mock(KubeMaterialSessions.class);
        var orchestrator = org.springframework.test.util.ReflectionTestUtils.getField(loop, "orchestrator");
        org.springframework.test.util.ReflectionTestUtils.setField(orchestrator, "kubeMaterials", material);
        when(material.modelEvidence(24L, "alice")).thenReturn("只读证据")
            .thenThrow(new com.aiops.common.BizException(409, "证据已撤回"));
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenThrow(new LlmException(LlmException.Kind.PERMANENT, "stream unsupported", 400, null));
        ToolContext context = new ToolContext("alice", null, null, TaskMode.MATERIAL).withSession(24L, false);
        org.junit.jupiter.api.Assertions.assertThrows(com.aiops.common.BizException.class,
            () -> loop.run(historyWith("只读证据"), context, event -> {}, approveEverything()));
        verify(rawClient, never()).postJson(anyString(), anyString());
    }

    @Test
    void queuedKubeQuestionReadsUpdatedEvidenceWithoutSavingItToTranscript() {
        var material = mock(KubeMaterialSessions.class);
        var orchestrator = org.springframework.test.util.ReflectionTestUtils.getField(loop, "orchestrator");
        org.springframework.test.util.ReflectionTestUtils.setField(orchestrator, "kubeMaterials", material);
        when(material.modelEvidence(24L, "alice")).thenReturn("Pod 正在启动", "已加入第二次采样");
        when(rawClient.postStream(anyString(), any(), any(), any())).thenReturn(finalAnswer("核对完成"));
        var pending = new java.util.ArrayDeque<>(List.of("请核对第二次采样"));
        var history = historyWith("分析应用");
        var target = new ToolContext("alice", null, null, TaskMode.MATERIAL).withSession(24L, false);
        loop.run(history, target, event -> {}, approveEverything(), null, () -> false, pending::poll);
        var payload = ArgumentCaptor.forClass(ObjectNode.class);
        verify(rawClient, times(2)).postStream(anyString(), payload.capture(), any(), any());
        assertTrue(payload.getAllValues().getFirst().toString().contains("Pod 正在启动"));
        assertTrue(payload.getAllValues().getLast().toString().contains("已加入第二次采样"));
        assertFalse(history.stream().anyMatch(m -> m.content != null && m.content.contains("本次排查的只读证据")));
    }

    @Test
    void transientLlmError_isRetriedAndSucceeds() {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenThrow(new LlmException(LlmException.Kind.TRANSIENT, "网络异常"))
            .thenReturn(finalAnswer("查完了，磁盘没问题"));

        List<AgentEvent> events = new ArrayList<>();
        String answer = loop.run(historyWith("磁盘满了吗"),
            new ToolContext("admin", 1L), events::add, approveEverything());

        assertTrue(answer.contains("磁盘没问题"), "重试成功后应拿到最终回答，实际：" + answer);
        verify(rawClient, times(2)).postStream(anyString(), any(), any(), any());
    }

    @Test
    void emptyModelStopsBeforeCallingUpstream() {
        when(llmConfig.model()).thenReturn(" ");
        LlmException error = org.junit.jupiter.api.Assertions.assertThrows(LlmException.class,
            () -> loop.run(historyWith("你好"), new ToolContext("admin", 1L), e -> {}, approveEverything()));
        assertTrue(error.getMessage().contains("模型设置"));
        verify(rawClient, never()).postStream(anyString(), any(), any(), any());
        verify(rawClient, never()).postJson(anyString(), anyString());
    }

    @Test
    void permanentLlmError_isNotRetried() {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenThrow(new LlmException(LlmException.Kind.PERMANENT, "额度耗尽"));

        org.junit.jupiter.api.Assertions.assertThrows(LlmException.class,
            () -> loop.run(historyWith("你好"), new ToolContext("admin", 1L),
                e -> { }, approveEverything()));
        verify(rawClient, times(1)).postStream(anyString(), any(), any(), any());
    }

    // ==================== 2) 用户叫停 ====================

    @Test
    void cancelled_stopsBeforeCallingModel() {
        List<AgentEvent> events = new ArrayList<>();
        String answer = loop.run(historyWith("查一下磁盘"), new ToolContext("admin", 1L),
            events::add, approveEverything(), null, () -> true);

        assertTrue(answer.contains("停下来"), "应如实告知已停止，实际：" + answer);
        verify(rawClient, never()).postStream(anyString(), any(), any(), any());
        assertTrue(hasEvent(events, AgentEvent.Final.class),
            "应发出结束事件让前端恢复可输入状态");
    }

    // ==================== 3) 修复后允许复查同一条命令 ====================

    @Test
    void afterApprovedFix_sameCommandCanBeRerunForVerification() {
        String cmd = "systemctl restart nginx";

        // 第 1 轮：模型要求修复 → 需审批 → 批准 → 执行
        // 第 2 轮：模型想再跑一次同一条命令确认修复结果（复查）
        // 第 3 轮：模型给出结论
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(toolCall("c1", cmd))
            .thenReturn(toolCall("c1", cmd))
            .thenReturn(finalAnswer("nginx 已恢复正常"));

        // run() 每次都判为需审批；runApproved 执行
        when(execTool.run(any(), any())).thenReturn(new ExecCommandTool.Result(
            true, false, "修改类操作", null, "", "", 0, null));
        when(execTool.runApproved(any(), any(), anyString())).thenReturn(new ExecCommandTool.Result(
            false, false, null, 0, "Active: active (running)", "", 60, null));

        List<AgentEvent> events = new ArrayList<>();
        List<String> approvalIds = new ArrayList<>();
        String answer = loop.run(historyWith("nginx 挂了，帮我修"),
            new ToolContext("admin", 1L), events::add, (id, host, name, command, reason, purpose) -> {
                approvalIds.add(id);
                return true;
            });

        assertTrue(answer.contains("已恢复正常"));
        // 复查的那次也真的跑了 —— 如果没清防打转记录，第二次会被"重复命令"拦下
        verify(execTool, times(2)).run(any(), any());
        verify(execTool, times(2)).runApproved(any(), any(), anyString());
        assertEquals(2, new java.util.HashSet<>(approvalIds).size());
        assertEquals(approvalIds, events.stream().filter(AgentEvent.ApprovalNeeded.class::isInstance)
            .map(AgentEvent.ApprovalNeeded.class::cast).map(AgentEvent.ApprovalNeeded::getCallId).toList());
        assertFalse(hasEvent(events, AgentEvent.Failed.class),
            "不应出现失败事件");
    }

    // ==================== 3b) 自动模式下修复后同样允许复查 ====================

    /**
     * 上面那条用例只覆盖了「人工审批」路径（runApproved）。
     * 自动 / 全自动模式下写操作不经审批，走的是 run() 直接执行那条分支 ——
     * 那条分支原本既没清防打转记录、也没标记「已执行修复」，于是模型复查时
     * 会被「你刚刚已经执行过同一条命令了」挡回来，只能拿着修复前的旧结果下结论。
     */
    @ParameterizedTest
    @ValueSource(strings = {"df -h", "uptime", "free -m"})
    void afterAutoExecutedFix_sameCommandCanBeRerunForVerification(String readCmd) {
        String fixCmd = "systemctl restart nginx";

        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(toolCall("c1", readCmd))   // 先看一眼磁盘
            .thenReturn(toolCall("c2", fixCmd))    // 执行修复（自动模式，不经审批）
            .thenReturn(toolCall("c3", readCmd))   // 复查：再跑一次同一条命令
            .thenReturn(finalAnswer("已修复，复查通过"));

        ExecCommandTool.Result readResult =
            new ExecCommandTool.Result(false, false, null, 0, "Filesystem  Use%", "", 50, null);
        ExecCommandTool.Result fixResult =
            new ExecCommandTool.Result(false, false, null, 0, "restarted", "", 60, null).asWrite();

        when(execTool.run(any(), any()))
            .thenReturn(readResult)      // c1 只读
            .thenReturn(fixResult)       // c2 写操作，直接执行
            .thenReturn(readResult);     // c3 复查

        List<AgentEvent> events = new ArrayList<>();
        String answer = loop.run(historyWith("磁盘满了，帮我修"),
            new ToolContext("admin", 1L), events::add, approveEverything());

        assertTrue(answer.contains("复查通过"));
        // 复查那次必须真的跑起来 —— 防打转记录若没在写操作后清掉，第三次不会调 run()
        verify(execTool, times(3)).run(any(), any());
        verify(execTool, never()).runApproved(any(), any(), anyString());
        assertFalse(hasEvent(events, AgentEvent.Failed.class), "不应出现失败事件");
    }

    // ==================== 4) 自审必须在执行之前 ====================

    @ParameterizedTest
    @ValueSource(strings = {"格式化磁盘不可逆", "拒绝", "manual review"})
    void selfReview_runsBeforeExecution(String reason) {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(toolCall("c1", "mkfs.ext4 /dev/sdb"))
            .thenReturn(finalAnswer("好的，这条我不执行"));

        when(reviewer.reviewIfRequired(any(), any(), any(), any(), any()))
            .thenReturn(new LlmReviewer.Verdict(
                LlmReviewer.Risk.HIGH, false, reason));

        List<AgentEvent> events = new ArrayList<>();
        String answer = loop.run(historyWith("把这块盘格式化一下"),
            new ToolContext("admin", 1L), events::add, approveEverything());

        // 关键断言：自审判为高风险的命令，一次都不能落到执行通道上。
        // 修复前 run() 会先真的执行，再补一句「已拒绝执行」—— 命令已经跑过了。
        verify(execTool, never()).run(any(), any());
        verify(execTool, never()).runApproved(any(), any(), anyString());
        assertTrue(hasEvent(events, AgentEvent.Review.class),
            "自审结论应推给前端，让用户看见它为什么被拒");
        assertTrue(firstEvent(events, AgentEvent.ToolResult.class).isWithoutCall());
        assertEquals("好的，这条我不执行", answer);
    }

    // ==================== 5) 结论块 → 结论卡 ====================

    @Test
    void finalAnswerWithReportBlock_emitsCleanTextAndReportEvent() {
        String body = "查清楚了，不是崩溃，是配置拼写错误。\n\n"
            + "---REPORT---\n"
            + "严重度: high\n"
            + "根因: nginx.conf 第 47 行 gzip_von 拼写错误，配置无法解析\n"
            + "证据: systemctl status nginx 显示 Active: failed\n"
            + "      sed -n '45,50p' nginx.conf 第 47 行是 gzip_von\n"
            + "修复命令: sed -i 's/gzip_von/gzip_vary/' /etc/nginx/nginx.conf\n"
            + "复查: 需要\n"
            + "---END---";

        when(rawClient.postStream(anyString(), any(), any(), any())).thenReturn(finalAnswer(body));

        List<AgentEvent> events = new ArrayList<>();
        String answer = loop.run(historyWith("nginx 怎么了"),
            new ToolContext("admin", 1L), events::add, approveEverything());

        // 气泡里不带结论块
        assertFalse(answer.contains("---REPORT---"), "结论块不应留在正文里：" + answer);
        assertTrue(answer.contains("查清楚了"));

        AgentEvent.Report report = firstEvent(events, AgentEvent.Report.class);

        assertTrue(report != null, "应发出 Report 事件供前端渲染结论卡");
        assertEquals("high", report.getSeverity(), "严重度应归一化为 high");
        assertTrue(report.getRootCause().contains("gzip_von"));
        assertTrue(report.getEvidence().contains("Active: failed"));
        assertTrue(report.getEvidence().contains("sed -n"), "证据的多行续行应并入同一字段");
        assertTrue(report.getFixCommand().contains("sed -i"));
        assertFalse(report.isFixExecuted(), "本轮没执行修复，不应显示修复横幅");
    }

    @Test
    void executableVerificationAndExpectedResultReachLiveReportWithHost() {
        String body = "---REPORT---\n严重度: high\n根因: service down\n修复命令: systemctl restart nginx\n"
            + "复查: 需要\n复查命令: curl -fsS http://localhost/health\n复查标准: 返回 healthy\n---END---";
        when(rawClient.postStream(anyString(), any(), any(), any())).thenReturn(finalAnswer(body));
        List<AgentEvent> events = new ArrayList<>();
        loop.run(historyWith("check nginx"), new ToolContext("alice", 7L), events::add, approveEverything());
        AgentEvent.Report report = firstEvent(events, AgentEvent.Report.class);
        assertEquals("curl -fsS http://localhost/health", report.getVerify());
        assertEquals("返回 healthy", report.getVerifyExpected());
        assertEquals(7L, report.getHostId());
    }

    @Test
    void panelCheckPublishesRealToolEventsAndEnforcesReadOnlyContext() {
        when(execTool.run(any(), any())).thenAnswer(inv -> {
            ToolContext ctx = inv.getArgument(1);
            assertEquals(TaskMode.DIAGNOSE, ctx.taskMode());
            assertTrue(ctx.consultationOnly());
            return new ExecCommandTool.Result(false, false, null, 0, "actual output", "", 12, null);
        });
        List<AgentEvent> events = new ArrayList<>();
        String output = loop.runReadOnly("df -h", 7L, new ToolContext("alice", 7L), events::add);
        assertTrue(output.contains("actual output"));
        assertEquals(7L, firstEvent(events, AgentEvent.ToolCall.class).getHostId());
        assertEquals("actual output", firstEvent(events, AgentEvent.ToolResult.class).getStdout());
    }

    @Test
    void commandResultIsRedactedInModelHistoryAndLiveEvents() {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(toolCall("c1", "df -h"))
            .thenReturn(finalAnswer("完成"));
        when(execTool.run(any(), any())).thenReturn(new ExecCommandTool.Result(
            false, false, null, 0, "usage=90%\npassword=example-secret", "", 12, null));
        List<AgentLoop.Msg> history = historyWith("检查磁盘");
        List<AgentEvent> events = new ArrayList<>();

        loop.run(history, new ToolContext("admin", 1L), events::add, approveEverything());

        assertTrue(history.stream().anyMatch(m -> "tool".equals(m.role) && m.content.contains("usage=90%")));
        assertFalse(history.stream().anyMatch(m -> m.content != null && m.content.contains("example-secret")));
        assertFalse(firstEvent(events, AgentEvent.ToolResult.class).getStdout().contains("example-secret"));
    }

    @Test
    void finalAnswerWithoutReportBlock_stillWorksAsPlainText() {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(finalAnswer("还在查，还没查完。"));

        List<AgentEvent> events = new ArrayList<>();
        String answer = loop.run(historyWith("看看日志"),
            new ToolContext("admin", 1L), events::add, approveEverything());

        assertEquals("还在查，还没查完。", answer);
        assertFalse(hasEvent(events, AgentEvent.Report.class),
            "没有结论块就不该有 Report 事件");
    }

    @Test
    void reportAfterApprovedFix_isFlaggedAsExecuted() {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(toolCall("c1", "systemctl restart nginx"))
            .thenReturn(finalAnswer("已重启。\n\n---REPORT---\n严重度: high\n根因: 服务挂了\n"
                + "证据: Active: failed\n修复命令: systemctl restart nginx\n复查: 需要\n---END---"));
        when(execTool.run(any(), any())).thenReturn(new ExecCommandTool.Result(
            true, false, "修改类操作", null, "", "", 0, null));
        when(execTool.runApproved(any(), any(), anyString())).thenReturn(new ExecCommandTool.Result(
            false, false, null, 0, "Active: active", "", 60, null));

        List<AgentEvent> events = new ArrayList<>();
        loop.run(historyWith("修一下 nginx"), new ToolContext("admin", 1L),
            events::add, approveEverything());

        AgentEvent.Report report = firstEvent(events, AgentEvent.Report.class);

        assertTrue(report != null, "应发出 Report 事件");
        assertTrue(report.isFixExecuted(), "执行过审批通过的修复，卡片应显示修复横幅");
    }

    // ==================== 5) 结论块里的"选项"（点选继续）====================

    @Test
    void reportWithOptions_parsesBulletList() {
        String body = "查清楚了，有两种修法。\n\n"
            + "---REPORT---\n"
            + "严重度: medium\n"
            + "根因: 配置里 gzip_von 拼错\n"
            + "证据: Active: failed\n"
            + "修复命令: 无\n"
            + "复查: 需要\n"
            + "选项:\n"
            + "- 直接修好并重启 nginx\n"
            + "- 先只备份配置，不动服务\n"
            + "1. 把完整配置贴给我看\n"
            + "---END---";

        when(rawClient.postStream(anyString(), any(), any(), any())).thenReturn(finalAnswer(body));

        List<AgentEvent> events = new ArrayList<>();
        loop.run(historyWith("nginx 怎么了"), new ToolContext("admin", 1L),
            events::add, approveEverything());

        AgentEvent.Report report = firstEvent(events, AgentEvent.Report.class);

        assertTrue(report != null);
        assertEquals(3, report.getOptions().size(), "三个选项都应解析出来：" + report.getOptions());
        assertEquals("直接修好并重启 nginx", report.getOptions().get(0));
        assertEquals("先只备份配置，不动服务", report.getOptions().get(1));
        assertEquals("把完整配置贴给我看", report.getOptions().get(2), "数字编号也要能解析");
    }

    /**
     * 给出选项时还必须给出「推荐」：模型应明确推荐其中一项，
     * 而不是把选择成本全部推给用户。
     *
     * <p>界面通过字符串相等标记推荐项，因此模型必须原文照抄选项；
     * 这里断言解析结果与选项原文完全一致。
     */
    @Test
    void reportWithOptions_parsesRecommendation() {
        String body = "查清楚了，有两种修法。\n\n"
            + "---REPORT---\n"
            + "严重度: medium\n"
            + "根因: 配置里 gzip_von 拼错\n"
            + "证据: unknown directive gzip_von ... :46\n"
            + "修复命令: sed -i 's/gzip_von/gzip/' /etc/nginx/nginx.conf\n"
            + "复查: 需要\n"
            + "选项:\n"
            + "- 直接修好并重启 nginx\n"
            + "- 先只备份配置，不动服务\n"
            + "推荐: 直接修好并重启 nginx\n"
            + "---END---";

        when(rawClient.postStream(anyString(), any(), any(), any())).thenReturn(finalAnswer(body));

        List<AgentEvent> events = new ArrayList<>();
        loop.run(historyWith("nginx 怎么了"), new ToolContext("admin", 1L),
            events::add, approveEverything());

        AgentEvent.Report report = firstEvent(events, AgentEvent.Report.class);

        assertTrue(report != null);
        assertEquals(2, report.getOptions().size());
        assertEquals("直接修好并重启 nginx", report.getRecommend(),
            "推荐项必须是选项原文（界面按相等匹配标出推荐徽标）");
        assertTrue(report.getOptions().contains(report.getRecommend()),
            "推荐项应当是选项之一，否则界面上标不出来");
    }

    /** 没有推荐字段时为空串（老会话 / 模型没表态），界面只是不显示徽标 */
    @Test
    void reportWithoutRecommendation_leavesItEmpty() {
        String body = "---REPORT---\n严重度: none\n根因: 一切正常\n证据: 无\n"
            + "修复命令: 无\n复查: 不需要\n---END---";
        when(rawClient.postStream(anyString(), any(), any(), any())).thenReturn(finalAnswer(body));

        List<AgentEvent> events = new ArrayList<>();
        loop.run(historyWith("看看"), new ToolContext("admin", 1L), events::add, approveEverything());

        AgentEvent.Report report = firstEvent(events, AgentEvent.Report.class);

        assertTrue(report != null);
        assertEquals("", report.getRecommend());
    }

    @Test
    void reportWithoutOptions_optionsIsEmpty() {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(finalAnswer("查清楚了。\n\n---REPORT---\n严重度: low\n根因: 磁盘 85%\n"
                + "证据: df -h 显示 85%\n修复命令: 无\n复查: 不需要\n---END---"));

        List<AgentEvent> events = new ArrayList<>();
        loop.run(historyWith("磁盘怎么样"), new ToolContext("admin", 1L),
            events::add, approveEverything());

        AgentEvent.Report report = firstEvent(events, AgentEvent.Report.class);

        assertTrue(report != null);
        assertTrue(report.getOptions().isEmpty(), "没给选项就不该有按钮：" + report.getOptions());
    }

    @Test
    void bulletLineContainingColon_doesNotBreakFieldParsing() {
        // "- 修复第 47 行：改成 gzip_vary" 行里有冒号，
        // 若先按 key=value 解析会把 "- 修复第 47 行" 当成字段名
        String body = "有两种修法。\n\n---REPORT---\n"
            + "严重度: high\n根因: 拼写错误\n证据: Active: failed\n修复命令: 无\n复查: 需要\n"
            + "选项:\n- 修复第 47 行：改成 gzip_vary\n- 只备份不改\n---END---";

        when(rawClient.postStream(anyString(), any(), any(), any())).thenReturn(finalAnswer(body));

        List<AgentEvent> events = new ArrayList<>();
        loop.run(historyWith("怎么修"), new ToolContext("admin", 1L),
            events::add, approveEverything());

        AgentEvent.Report report = firstEvent(events, AgentEvent.Report.class);

        assertTrue(report != null);
        assertEquals("high", report.getSeverity(), "严重度不应被含冒号的列表项污染");
        assertEquals(2, report.getOptions().size());
        assertEquals("修复第 47 行：改成 gzip_vary", report.getOptions().get(0),
            "含冒号的选项内容应完整保留");
    }

    // ==================== 6) token 用量与上下文构成 ====================

    @Test
    void usageFromModelResponse_isReportedOnFinal() {
        ObjectNode resp = finalAnswer("查完了。");
        resp.putObject("usage").put("prompt_tokens", 18432).put("completion_tokens", 856);
        when(rawClient.postStream(anyString(), any(), any(), any())).thenReturn(resp);

        UsageStat u = finalOf(runAndCollect("磁盘呢")).getUsage();

        assertEquals(18432, u.promptTokens(), "输入 token 应随本轮上报");
        assertEquals(856, u.completionTokens(), "输出 token 应随本轮上报");
        assertEquals(19288, u.totalTokens(), "总量 = 输入 + 输出");
        assertEquals(18432, u.contextTokens(), "上下文占用 = 最新一次请求的输入");
        assertEquals(128000, u.contextWindow(), "窗口大小来自配置");
    }

    @Test
    void usage_isPushedEveryRound_notOnlyAtTheEnd() {
        // 一轮里模型先调工具、再回答 = 两次模型调用，就该有两个 Usage 事件。
        // 只在 Final 推的话，整轮跑完之前界面是静止的 —— 而那段正是最需要
        // 看"上下文涨到哪了"的时候
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(toolCall("c1", "df -h"))
            .thenReturn(finalAnswer("磁盘还行。"));
        // 只读命令，不进审批分支
        when(execTool.run(any(), any())).thenReturn(new ExecCommandTool.Result(
            false, false, null, 0, "/dev/sda1 40% /", "", 12, null));

        List<AgentEvent> events = runAndCollect("看看磁盘");

        long pushed = countEvent(events, AgentEvent.Usage.class);
        assertEquals(2, pushed, "每次模型调用都应推一个 Usage 事件");
    }

    @Test
    void cacheAndReasoningTokens_acceptBothProviderNamingStyles() {
        // 缓存读各家叫法不同：DeepSeek 是平铺的 prompt_cache_hit_tokens，
        // OpenAI 风格是嵌套的 prompt_tokens_details.cached_tokens。
        // 只认一种的话，换个厂商这个数字就永远空着
        ObjectNode deepseek = finalAnswer("好了。");
        ObjectNode dsUsage = deepseek.putObject("usage");
        dsUsage.put("prompt_tokens", 21000).put("completion_tokens", 120);
        dsUsage.put("prompt_cache_hit_tokens", 16384);
        dsUsage.putObject("completion_tokens_details").put("reasoning_tokens", 96);

        when(rawClient.postStream(anyString(), any(), any(), any())).thenReturn(deepseek);
        UsageStat ds = finalOf(runAndCollect("你好")).getUsage();
        assertEquals(16384, ds.cachedTokens().intValue(), "DeepSeek 字段名应被识别");
        assertEquals(96, ds.reasoningTokens().intValue(), "推理 token 应被识别");

        ObjectNode openai = finalAnswer("好了。");
        ObjectNode oaUsage = openai.putObject("usage");
        oaUsage.put("prompt_tokens", 21000).put("completion_tokens", 120);
        oaUsage.putObject("prompt_tokens_details").put("cached_tokens", 16384);

        when(rawClient.postStream(anyString(), any(), any(), any())).thenReturn(openai);
        UsageStat oa = finalOf(runAndCollect("你好")).getUsage();
        assertEquals(16384, oa.cachedTokens().intValue(), "OpenAI 字段名应被识别");
    }

    @Test
    void missingCacheFields_areNull_notZero() {
        // "厂商没这个字段"和"厂商报了 0"是两回事：前者界面整行隐藏，
        // 后者才该显示 0%。混成一个 0 会让界面出现看着像故障的"缓存命中 0%"
        ObjectNode resp = finalAnswer("好了。");
        resp.putObject("usage").put("prompt_tokens", 100).put("completion_tokens", 20);
        when(rawClient.postStream(anyString(), any(), any(), any())).thenReturn(resp);

        UsageStat u = finalOf(runAndCollect("你好")).getUsage();
        assertNull(u.cachedTokens(), "没报缓存字段就该是 null，而不是 0");
        assertNull(u.reasoningTokens(), "没报推理字段就该是 null，而不是 0");
    }

    @Test
    void contextBreakdown_splitsSystemToolsAndMessages() {
        ObjectNode resp = finalAnswer("好了。");
        resp.putObject("usage").put("prompt_tokens", 100).put("completion_tokens", 20);
        when(rawClient.postStream(anyString(), any(), any(), any())).thenReturn(resp);

        // 自己拼 history 而不是用 historyWith —— 后者只有一条 user 消息，
        // 拆出来的 system 段会是 0，等于没测到。真实会话里 AgentSessionService
        // 每次都会先塞一条 system
        List<AgentLoop.Msg> history = new ArrayList<>();
        history.add(new AgentLoop.Msg("system", "你是一个服务器运维助手，运行在一个运维平台里。"));
        history.add(new AgentLoop.Msg("user", "你好"));

        List<AgentEvent> events = new ArrayList<>();
        loop.run(history, new ToolContext("admin", 1L), events::add, approveEverything());

        UsageStat u = finalOf(events).getUsage();
        assertTrue(u.systemTokens() > 0, "system 提示词应被计价");
        assertTrue(u.toolsTokens() > 0, "工具定义应被计价");
        assertTrue(u.messageTokens() > 0, "对话消息应被计价");
    }

    @Test
    void missingUsage_isReportedAsZero_notCrash() {
        // 有些兼容实现不回 usage —— 必须是 0 而不是异常
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(finalAnswer("好了。"));

        List<AgentEvent> events = new ArrayList<>();
        String answer = loop.run(historyWith("你好"), new ToolContext("admin", 1L),
            events::add, approveEverything());

        AgentEvent.Final fin = finalOf(events);

        assertEquals("好了。", answer);
        // 三项全 0 —— 前端据此整个不显示用量（三个 0 会画出一个毫无意义的 0k 药丸）
        assertEquals(0, fin.getUsage().contextTokens());
        assertEquals(0, fin.getUsage().promptTokens());
        assertEquals(0, fin.getUsage().completionTokens());
    }

    /** 跑一轮并收集事件 */
    private List<AgentEvent> runAndCollect(String userMessage) {
        List<AgentEvent> events = new ArrayList<>();
        loop.run(historyWith(userMessage), new ToolContext("admin", 1L),
            events::add, approveEverything());
        return events;
    }

    /** 取最后一个 Final —— 正常情况只会有一个，取最后一个更稳 */
    private AgentEvent.Final finalOf(List<AgentEvent> events) {
        AgentEvent.Final found = null;
        for (int i = 0; i < events.size(); i++) {
            if (events.get(i) instanceof AgentEvent.Final) {
                found = (AgentEvent.Final) events.get(i);
            }
        }
        return found;
    }

    private static <T> T firstEvent(List<AgentEvent> events, Class<T> type) {
        for (int i = 0; i < events.size(); i++) {
            if (type.isInstance(events.get(i))) {
                return type.cast(events.get(i));
            }
        }
        return null;
    }

    private static int countEvent(List<AgentEvent> events, Class<?> type) {
        int n = 0;
        for (int i = 0; i < events.size(); i++) {
            if (type.isInstance(events.get(i))) {
                n++;
            }
        }
        return n;
    }

    private static boolean hasEvent(List<AgentEvent> events, Class<?> type) {
        return countEvent(events, type) > 0;
    }

    // ==================== 排队发送 / 直接插入 ====================

    /**
     * 收件箱里有消息时，模型想收尾也收不了 —— 要把那条消息当下一轮的 user 继续跑。
     *
     * <p>这是"用户在 AI 思考时继续发消息"的落点：前端把消息交给后端入队
     * （AgentController），循环在这里消费（inboxDrainer）。少了这一步，
     * 用户的消息就只能等到下一轮才生效，或者被直接丢掉。
     */
    @Test
    void inboxMessage_beforeFinal_continuesInsteadOfEnding() {
        // 模型两次都想收尾
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(finalAnswer("第一轮的结论。"))
            .thenReturn(finalAnswer("结合你补充的问题，第二轮的结论。"));

        // 收件箱第一次给出一条消息，之后为空（模拟用户只插了一句）
        java.util.Deque<String> inbox = new java.util.ArrayDeque<>();
        inbox.add("顺便看看内存");

        List<AgentEvent> events = new ArrayList<>();
        String answer = loop.run(
            historyWith("磁盘满了吗"),
            new ToolContext("admin", 1L),
            events::add,
            approveEverything(),
            null,
            null,
            () -> inbox.poll());

        assertEquals("结合你补充的问题，第二轮的结论。", answer,
            "收件箱里有消息时必须继续跑，而不是就此收尾");

        // 只该有一个 Final（最终那个），中途那次不能发 —— 否则前端会显示两个结算行
        long finals = countEvent(events, AgentEvent.Final.class);
        assertEquals(1, finals, "插入消息时中途不该发 Final");

        // 模型被调了两次：第一次答完发现收件箱有货，第二次才真正收尾
        verify(rawClient, times(2)).postStream(anyString(), any(), any(), any());
    }

    /**
     * 插入消息导致「中途继续」时，这一轮同样要触发持久化回调。
     *
     * <p>原来收件箱有货就直接 {@code continue}，跳过了 notifyRound ——
     * 这一轮的助手回复与插入的用户消息永远落不了库，重开会话就少一段。
     */
    @Test
    void inboxMessage_roundCallbackStillFires() {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(finalAnswer("第一轮的结论。"))
            .thenReturn(finalAnswer("第二轮的结论。"));

        java.util.Deque<String> inbox = new java.util.ArrayDeque<>();
        inbox.add("顺便看看内存");

        List<Integer> froms = new ArrayList<>();
        List<Integer> sizes = new ArrayList<>();
        AgentLoop.RoundListener listener = (hist, from) -> {
            froms.add(from);
            sizes.add(hist.size());
        };

        loop.run(historyWith("磁盘满了吗"),
            new ToolContext("admin", 1L),
            events -> { },
            approveEverything(),
            listener,
            null,
            () -> inbox.poll());

        assertEquals(1, froms.size(), "插入消息的那一轮也必须触发持久化回调");
        assertTrue(sizes.get(0) > froms.get(0),
            "回调区间必须包含这一轮新产生的消息");
    }

    /**
     * 工具循环中插入的消息也必须被读到。
     *
     * <p>真 bug：原来只在「最终回答」时检查收件箱。AI 如果长时间反复调用工具
     * （比如轮询 docker pull 进度），用户插入的话会一直躺在队列里，表现就是「插入没效果」。
     */
    @ParameterizedTest
    @ValueSource(strings = {"正常应该是走 docker.io 官方镜像站的", "另一个问题", "message-27"})
    void insertedMessage_isSeenByModelDuringToolLoop(String extra) {
        when(execTool.run(any(), any())).thenReturn(new ExecCommandTool.Result(
            false, false, null, 0, "mysql 容器正在运行", "", 10, null));
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(toolCall("c1", "docker ps"))
            .thenReturn(finalAnswer("好的，改走官方镜像源。"));

        java.util.Deque<String> inbox = new java.util.ArrayDeque<>();
        inbox.add(extra);

        loop.run(historyWith("装 docker"),
            new ToolContext("admin", 1L),
            events -> { },
            approveEverything(),
            null,
            null,
            () -> inbox.poll());

        // 第二次请求的上下文里必须能看到用户插入的那句话
        ArgumentCaptor<ObjectNode> captor = ArgumentCaptor.forClass(ObjectNode.class);
        verify(rawClient, times(2)).postStream(anyString(), captor.capture(), any(), any());
        String secondPayload = captor.getAllValues().get(1).toString();
        assertTrue(secondPayload.contains(extra),
            "工具轮次结束后插入的消息必须进入下一轮请求：" + secondPayload);
    }

    /**
     * 带结论块的最终回答只应落一份，且不把 ---REPORT--- 协议标记写进会话历史。
     *
     * <p>原来 recordAssistant 存的是含标记的原文，而 runLoop 最终返回的是剥离后的文本，
     * 「是否已存过」比较不相等 → 同一段回答被追加第二次（重开会话显示两遍）。
     */
    @Test
    void finalAnswer_reportBlock_isStoredCleanlyOnce() {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(finalAnswer("磁盘满了。\n---REPORT---\n严重度: 高\n根因: 日志占满\n---END---"));

        List<AgentLoop.Msg> history = historyWith("磁盘满了吗");
        String answer = loop.run(history, new ToolContext("admin", 1L),
            events -> { }, approveEverything());

        AgentLoop.Msg last = history.get(history.size() - 1);
        assertEquals("assistant", last.role);
        assertFalse(last.content.contains("---REPORT---"),
            "协议标记不应写进会话历史：" + last.content);
        assertEquals(answer, last.content,
            "存进历史的文本必须与返回给前端的清理文本一致，否则会被当成两条回答");
    }

    /** 收件箱为空时行为不变：答完就结束 */
    @Test
    void emptyInbox_endsAsUsual() {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(finalAnswer("查完了。"));

        List<AgentEvent> events = new ArrayList<>();
        String answer = loop.run(
            historyWith("看看磁盘"),
            new ToolContext("admin", 1L),
            events::add,
            approveEverything(),
            null,
            null,
            () -> null);

        assertEquals("查完了。", answer);
        assertEquals(1, countEvent(events, AgentEvent.Final.class));
    }

    // ==================== 长输出的中间修剪 ====================

    /**
     * 短文本原样通过；长文本**头尾都保留**，中间标明省略了多少字符。
     *
     * <p>不能只保留前段：命令输出的关键信息常在末尾，
     * 例如 `journalctl -n 200` 的最新一条在最下面、报错往往最后才输出，
     * 只留开头会把结论切掉。
     */
    @Test
    void middle_keepsBothEnds() {
        String shortText = "df -h 输出很短";
        assertEquals(shortText, AgentLoop.middle(shortText, 100, 50), "没超预算就该原样返回");

        // 造一段"头尾可辨认"的长文本
        String head = "HEAD-" + "a".repeat(200);
        String middlePart = "b".repeat(500);
        String tail = "c".repeat(200) + "-TAIL";
        String longText = head + middlePart + tail;

        String out = AgentLoop.middle(longText, 100, 50);

        assertTrue(out.startsWith(head.substring(0, 100)), "头部要保留（前 100 字符）");
        assertTrue(out.endsWith(tail.substring(tail.length() - 50)), "尾部要保留（后 50 字符）");
        assertTrue(out.contains("中间省略"), "要明确标出省略了多少：" + out.substring(90, 160));
        // 省略的字符数要算对：总长 - 头 - 尾
        assertTrue(out.contains(String.valueOf(longText.length() - 100 - 50)),
            "省略计数要准：" + out.substring(90, 170));
    }

    // ==================== 无人值守巡检：模型提问就自动回答继续 ====================

    private static final String GENUI_QUESTION = "想先看哪方面？\n```genui\n"
        + "{\"type\":\"choice\",\"title\":\"想先看哪方面?\",\"options\":["
        + "{\"label\":\"磁盘空间\"},"
        + "{\"label\":\"整体健康巡检\",\"recommended\":true}]}\n```";

    private static final String NORMAL_REPORT = "巡检完成。\n---REPORT---\n严重度: none\n"
        + "根因: 一切正常\n证据: uptime 正常\n修复命令: 无\n复查: 不需要\n---END---";

    private static ToolContext inspectionContext() {
        return new ToolContext("admin", 1L, null,
            com.aiops.agent.TaskMode.DIAGNOSE, false,
            com.aiops.audit.CommandAudit.SOURCE_INSPECT);
    }

    @Test
    void unattendedInspection_autoAnswersChoiceAndFinishes() {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(finalAnswer(GENUI_QUESTION))
            .thenReturn(finalAnswer(NORMAL_REPORT));

        List<AgentLoop.Msg> history = historyWith("巡检");
        List<AgentEvent> events = new ArrayList<>();
        String answer = loop.run(history, inspectionContext(), events::add, (a, b, c, d, e, f) -> false);

        assertTrue(answer.contains("巡检完成"), "自动回答后应继续跑到结论，实际：" + answer);
        verify(rawClient, times(2)).postStream(anyString(), any(), any(), any());
        assertTrue(history.stream().anyMatch(m -> "user".equals(m.role)
                && m.content.contains("整体健康巡检")),
            "自动选择要作为用户回复进入历史，回看会话时才解释得清");
        AgentEvent.AutoChoice auto = firstEvent(events, AgentEvent.AutoChoice.class);
        assertTrue(auto != null && auto.getText().contains("整体健康巡检"),
            "要发一条系统说明，避免界面看起来像卡住");
        assertTrue(firstEvent(events, AgentEvent.Report.class) != null, "应拿到结论");
    }

    @Test
    void interactiveChat_doesNotAutoAnswer() {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(finalAnswer(GENUI_QUESTION));

        List<AgentEvent> events = new ArrayList<>();
        String answer = loop.run(historyWith("帮我看看"), new ToolContext("admin", 1L),
            events::add, approveEverything());

        verify(rawClient, times(1)).postStream(anyString(), any(), any(), any());
        assertTrue(answer.contains("想先看哪方面"), "有人看的会话应保留选项卡等用户点");
        assertTrue(firstEvent(events, AgentEvent.AutoChoice.class) == null,
            "交互会话不能替用户做选择");
    }

    @Test
    void unattendedInspection_givesUpAfterTwoAutoAnswers() {
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(finalAnswer(GENUI_QUESTION))
            .thenReturn(finalAnswer(GENUI_QUESTION))
            .thenReturn(finalAnswer(GENUI_QUESTION));

        List<AgentEvent> events = new ArrayList<>();
        loop.run(historyWith("巡检"), inspectionContext(), events::add, (a, b, c, d, e, f) -> false);

        // 1 次原始调用 + 最多 2 次自动回答；不能无限陪模型抛问题
        verify(rawClient, times(3)).postStream(anyString(), any(), any(), any());
        assertEquals(2, countEvent(events, AgentEvent.AutoChoice.class));
    }

    // ==================== 长输出的中间修剪 ====================

    @Test
    void middle_handlesNull() {
        assertEquals("", AgentLoop.middle(null, 10, 10));
    }
}
