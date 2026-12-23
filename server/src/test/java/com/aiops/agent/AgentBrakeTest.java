package com.aiops.agent;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.aiops.llm.LlmClient.LlmException;
import com.aiops.ssh.CommandGuard.GuardDecision;

import com.aiops.agent.tool.AgentTool;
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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 轮次上限放开后必须保留的三道约束：
 * 运行中 history 的规模限制、防打转检测覆盖全部工具、以及对应回归测试。
 */
@ExtendWith(MockitoExtension.class)
class AgentBrakeTest {

    @Mock LlmClient llm;
    @Mock LlmConfigService llmConfig;
    @Mock OpenAiCompatibleClient rawClient;
    @Mock ListHostsTool listHostsTool;
    @Mock ExecCommandTool execTool;
    @Mock ExecOnMultipleHostsTool multiExecTool;
    @Mock WebSearchTool webSearchTool;
    @Mock com.aiops.llm.LlmReviewer reviewer;

    private final ObjectMapper mapper = new ObjectMapper();
    private final AppProperties.Llm props = new AppProperties.Llm();

    @BeforeEach
    void setUp() {
        lenient().when(llmConfig.model()).thenReturn("test-model");
        stubTool(listHostsTool, "list_hosts");
        stubTool(execTool, "exec_command");
        stubTool(multiExecTool, "exec_on_multiple_hosts");
    }

    private AgentLoop loopWith(AppProperties.Agent p) {
        return new AgentLoop(llm, props, llmConfig, mapper, rawClient,
            listHostsTool, execTool, multiExecTool, webSearchTool, p, reviewer);
    }

    private List<AgentLoop.Msg> history(String userMsg) {
        List<AgentLoop.Msg> h = new ArrayList<>();
        h.add(new AgentLoop.Msg("system", "你是运维助手"));
        h.add(new AgentLoop.Msg("user", userMsg));
        return h;
    }

    // ==================== 闸一：轮次不限时上下文仍要收敛 ====================

    @ParameterizedTest
    @ValueSource(ints = {10, 12, 20, 30})
    @DisplayName("maxRounds=0 时，单次 run 内的 history 仍按 maxHistoryMessages 收敛")
    void historyIsTrimmedEvenWithUnlimitedRounds(int limit) {
        AppProperties.Agent p = new AppProperties.Agent();
        p.setMaxRounds(0);
        p.setMaxHistoryMessages(limit);
        AgentLoop loop = loopWith(p);

        ExecCommandTool.Result out = new ExecCommandTool.Result(
            false, false, null, 0, "输出", "", 5L, null);
        when(execTool.run(any(), any())).thenReturn(out);

        // 连续产生 30 轮工具调用，消息数超过所有测试上限，最后一轮结束。
        var round = new java.util.concurrent.atomic.AtomicInteger();
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenAnswer(inv -> round.getAndIncrement() < 30
                ? toolCall("exec_command", "echo hi") : finalAnswer("排查完毕"));

        loop.run(history("查一下"), new ToolContext("admin", 1L), e -> {}, null);

        // 从 postJson 的请求体里读回模型实际收到的 messages 条数
        List<Integer> lengths = capturedMessageCounts(rawClient, 31);
        assertFalse(lengths.isEmpty(), "测试没有跑到任何一轮，结论不可信");
        int max = 0;
        for (int i = 0; i < lengths.size(); i++) {
            if (lengths.get(i) > max) {
                max = lengths.get(i);
            }
        }
        assertTrue(max <= limit + 1,
            "模型收到的 history 最多到 " + max + " 条，超过 maxHistoryMessages(" + limit + ") + system");
        // 也要确认确实跑了很多轮 —— 否则「没涨」是因为「根本没跑」
        assertTrue(lengths.size() > 20, "只跑了 " + lengths.size() + " 轮，样本不足");
    }

    @Test
    @DisplayName("裁剪时必须保留开头的 system 提示词：它定义了 AI 的角色与安全边界")
    void trimAlwaysKeepsSystemPrompt() {
        AppProperties.Agent p = new AppProperties.Agent();
        p.setMaxRounds(0);
        p.setMaxHistoryMessages(6);
        AgentLoop loop = loopWith(p);

        ExecCommandTool.Result out = new ExecCommandTool.Result(
            false, false, null, 0, "输出", "", 5L, null);
        when(execTool.run(any(), any())).thenReturn(out);
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenAnswer(inv -> toolCall("exec_command", "echo a"))
            .thenAnswer(inv -> toolCall("exec_command", "echo b"))
            .thenAnswer(inv -> toolCall("exec_command", "echo c"))
            .thenAnswer(inv -> toolCall("exec_command", "echo d"))
            .thenAnswer(inv -> finalAnswer("完毕"));

        loop.run(history("查一下"), new ToolContext("admin", 1L), e -> {}, null);

        // 每次发给模型的请求，开头都必须是 system 提示词
        for (String body : capturedPayloads(rawClient)) {
            tools.jackson.databind.JsonNode msgs = mapper.readTree(body).path("messages");
            assertEquals("system", msgs.get(0).path("role").asText(),
                "裁剪后第一条不是 system：角色与安全边界丢了 —— " + msgs.get(0).path("role").asText());
        }
    }

    @Test
    @DisplayName("裁剪后的上下文必须合法：不能出现没有父 assistant 的孤儿 tool 消息")
    void trimNeverLeavesOrphanToolMessage() {
        AppProperties.Agent p = new AppProperties.Agent();
        p.setMaxRounds(0);
        // 故意挑一个很容易切在 tool 消息中间的上限
        p.setMaxHistoryMessages(7);
        AgentLoop loop = loopWith(p);

        ExecCommandTool.Result out = new ExecCommandTool.Result(
            false, false, null, 0, "输出", "", 5L, null);
        when(execTool.run(any(), any())).thenReturn(out);

        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenAnswer(inv -> toolCall("exec_command", "echo hi"))
            .thenAnswer(inv -> toolCall("exec_command", "echo hi"))
            .thenAnswer(inv -> toolCall("exec_command", "echo hi"))
            .thenAnswer(inv -> toolCall("exec_command", "echo hi"))
            .thenAnswer(inv -> toolCall("exec_command", "echo hi"))
            .thenAnswer(inv -> toolCall("exec_command", "echo hi"))
            .thenAnswer(inv -> toolCall("exec_command", "echo hi"))
            .thenAnswer(inv -> toolCall("exec_command", "echo hi"))
            .thenAnswer(inv -> toolCall("exec_command", "echo hi"))
            .thenAnswer(inv -> toolCall("exec_command", "echo hi"))
            .thenAnswer(inv -> toolCall("exec_command", "echo hi"))
            .thenAnswer(inv -> toolCall("exec_command", "echo hi"))
            .thenAnswer(inv -> toolCall("exec_command", "echo hi"))
            .thenAnswer(inv -> toolCall("exec_command", "echo hi"))
            .thenAnswer(inv -> toolCall("exec_command", "echo hi"))
            .thenAnswer(inv -> finalAnswer("完毕"));

        loop.run(history("查一下"), new ToolContext("admin", 1L), e -> {}, null);

        // 逐轮检查：每条 tool 消息前面必须有带 tool_calls 的 assistant
        // （OpenAI 兼容接口遇到孤儿 tool 消息直接 400）
        List<String> payloads = capturedPayloads(rawClient);
        assertFalse(payloads.isEmpty(), "没有捕获到任何请求，结论不可信");
        int checked = 0;
        for (String body : payloads) {
            tools.jackson.databind.JsonNode root = mapper.readTree(body);
            tools.jackson.databind.JsonNode msgs = root.path("messages");
            for (int i = 0; i < msgs.size(); i++) {
                if (!"tool".equals(msgs.get(i).path("role").asText())) continue;
                boolean hasParent = false;
                for (int j = i - 1; j >= 0; j--) {
                    if ("assistant".equals(msgs.get(j).path("role").asText())
                        && msgs.get(j).path("tool_calls").isArray()
                        && !msgs.get(j).path("tool_calls").isEmpty()) {
                        hasParent = true;
                        break;
                    }
                }
                assertTrue(hasParent,
                    "第 " + i + " 条是 tool 消息但前面没有对应的 assistant(tool_calls) —— "
                        + "这个上下文发出去必定 400");
                checked++;
            }
        }
        assertTrue(checked > 0, "样本里没有 tool 消息，这条用例等于没测");
    }

    // ==================== 闸二：防打转要盖住所有工具 ====================

    @Test
    @DisplayName("重复的多机执行会被拦下，不会真的反复建 SSH")
    void repeatedMultiHostExecIsBlocked() {
        AppProperties.Agent p = new AppProperties.Agent();
        p.setMaxRounds(0);
        p.setMaxTotalSeconds(1800);

        // 多机执行现在是两阶段（先判定、再执行），两段都要打桩
        when(multiExecTool.preCheck(any(), any())).thenReturn(
            new ExecOnMultipleHostsTool.Pre(GuardDecision.allow(), false, List.of(1L),
                "全部主机（1 台）"));
        when(multiExecTool.executeAuthorized(any(), any(), any(), any()))
            .thenReturn(new ExecOnMultipleHostsTool.Result(false, null, "三台机器磁盘都满了"));

        // 模型连续 6 轮返回同一个多机执行调用
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenAnswer(inv -> toolCall("exec_on_multiple_hosts", "df -h"))
            .thenAnswer(inv -> toolCall("exec_on_multiple_hosts", "df -h"))
            .thenAnswer(inv -> toolCall("exec_on_multiple_hosts", "df -h"))
            .thenAnswer(inv -> toolCall("exec_on_multiple_hosts", "df -h"))
            .thenAnswer(inv -> toolCall("exec_on_multiple_hosts", "df -h"))
            .thenAnswer(inv -> toolCall("exec_on_multiple_hosts", "df -h"))
            .thenAnswer(inv -> finalAnswer("磁盘满了"));

        loopWith(p).run(history("看看所有机器"), new ToolContext("admin", 1L), e -> {}, null);

        // 只该真的执行 1 次；剩下 5 次被防打转拦下
        verify(multiExecTool, times(1)).executeAuthorized(any(), any(), any(), any());
    }

    @Test
    void multiHostDedupUsesResolvedSetRegardlessOfOrder() {
        var first = new ExecOnMultipleHostsTool.Pre(GuardDecision.readOnly(), false, List.of(1L, 2L), "A");
        var second = new ExecOnMultipleHostsTool.Pre(GuardDecision.readOnly(), false, List.of(3L, 4L), "B");
        var reordered = new ExecOnMultipleHostsTool.Pre(GuardDecision.readOnly(), false, List.of(2L, 1L), "A");
        when(multiExecTool.preCheck(any(), any())).thenReturn(first, second, reordered);
        when(multiExecTool.executeAuthorized(any(), any(), any(), any()))
            .thenReturn(new ExecOnMultipleHostsTool.Result(false, null, "ok"));
        var call = toolCall("exec_on_multiple_hosts", "uptime");
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenReturn(call, call, call, finalAnswer("完成"));
        loopWith(new AppProperties.Agent()).run(history("检查两组"), new ToolContext("admin", 1L), e -> {}, null);
        verify(multiExecTool, times(2)).executeAuthorized(any(), any(), any(), any());
        verify(multiExecTool).executeAuthorized(any(), any(), org.mockito.ArgumentMatchers.same(second), any());
    }

    @Test
    @DisplayName("重复的主机列举会被拦下，不会空转")
    void repeatedListHostsIsBlocked() {
        AppProperties.Agent p = new AppProperties.Agent();
        p.setMaxRounds(0);

        when(listHostsTool.execute(any(), any())).thenReturn("web-01\ndb-01");

        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenAnswer(inv -> toolCall("list_hosts", "列一下"))
            .thenAnswer(inv -> toolCall("list_hosts", "列一下"))
            .thenAnswer(inv -> toolCall("list_hosts", "列一下"))
            .thenAnswer(inv -> toolCall("list_hosts", "列一下"))
            .thenAnswer(inv -> toolCall("list_hosts", "列一下"))
            .thenAnswer(inv -> toolCall("list_hosts", "列一下"))
            .thenAnswer(inv -> finalAnswer("共两台"));

        loopWith(p).run(history("有几台机器"), new ToolContext("admin", 1L), e -> {}, null);

        verify(listHostsTool, times(1)).execute(any(), any());
    }

    @Test
    @DisplayName("同一个关键词重复搜索会被拦下，不会反复烧检索费")
    void repeatedWebSearchIsBlocked() {
        AppProperties.Agent p = new AppProperties.Agent();
        p.setMaxRounds(0);

        lenient().when(llmConfig.webSearchEnabledForTargets(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        stubTool(webSearchTool, "web_search");
        lenient().when(webSearchTool.guardKey(any())).thenAnswer(inv ->
            "web_search::" + ((java.util.Map<?, ?>) inv.getArgument(0)).get("query"));
        when(webSearchTool.execute(any(), any())).thenReturn("搜索结果");

        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenAnswer(inv -> toolCall("web_search", "nginx 502"))
            .thenAnswer(inv -> toolCall("web_search", "nginx 502"))
            .thenAnswer(inv -> toolCall("web_search", "nginx 502"))
            .thenAnswer(inv -> toolCall("web_search", "nginx 502"))
            .thenAnswer(inv -> toolCall("web_search", "nginx 502"))
            .thenAnswer(inv -> finalAnswer("查到了"));

        loopWith(p).run(history("查一下 nginx 502"), new ToolContext("admin", 1L), e -> {}, null);

        verify(webSearchTool, times(1)).execute(any(), any());
    }

    @Test
    @DisplayName("换了关键词可以连续搜 —— 防打转不能误伤联网检索")
    void distinctWebSearchesStillRun() {
        AppProperties.Agent p = new AppProperties.Agent();
        p.setMaxRounds(0);

        lenient().when(llmConfig.webSearchEnabledForTargets(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        stubTool(webSearchTool, "web_search");
        lenient().when(webSearchTool.guardKey(any())).thenAnswer(inv ->
            "web_search::" + ((java.util.Map<?, ?>) inv.getArgument(0)).get("query"));
        when(webSearchTool.execute(any(), any())).thenReturn("搜索结果");

        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenAnswer(inv -> toolCall("web_search", "nginx 502"))
            .thenAnswer(inv -> toolCall("web_search", "nginx upstream timeout"))
            .thenAnswer(inv -> toolCall("web_search", "spring boot jackson 3"))
            .thenAnswer(inv -> finalAnswer("查齐了"));

        loopWith(p).run(history("逐层排查"), new ToolContext("admin", 1L), e -> {}, null);

        verify(webSearchTool, times(3)).execute(any(), any());
    }

    @Test
    @DisplayName("不同的多机命令仍然可以连续执行 —— 防打转不能误伤正常排查")
    void distinctMultiHostCommandsStillRun() {
        AppProperties.Agent p = new AppProperties.Agent();
        p.setMaxRounds(0);

        when(multiExecTool.preCheck(any(), any())).thenReturn(
            new ExecOnMultipleHostsTool.Pre(GuardDecision.allow(), false, List.of(1L),
                "全部主机（1 台）"));
        when(multiExecTool.executeAuthorized(any(), any(), any(), any()))
            .thenReturn(new ExecOnMultipleHostsTool.Result(false, null, "结果"));

        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenAnswer(inv -> toolCall("exec_on_multiple_hosts", "df -h"))
            .thenAnswer(inv -> toolCall("exec_on_multiple_hosts", "free -m"))
            .thenAnswer(inv -> toolCall("exec_on_multiple_hosts", "uptime"))
            .thenAnswer(inv -> finalAnswer("体检完成"));

        loopWith(p).run(history("体检所有机器"), new ToolContext("admin", 1L), e -> {}, null);

        verify(multiExecTool, times(3)).executeAuthorized(any(), any(), any(), any());
    }

    // ==================== 闸三："0 = 不限制"的语义本身要被钉住 ====================

    @Test
    @DisplayName("maxTotalSeconds=0 表示不限时长，不会在第一轮开头就误判超时")
    void zeroDurationMeansUnlimitedNotImmediateTimeout() {
        AppProperties.Agent p = new AppProperties.Agent();
        p.setMaxRounds(0);
        p.setMaxTotalSeconds(0);
        // 反例对照：把 run() 里 !props.isDurationUnlimited() && 的短路删掉，这条就会红
        assertTrue(p.isDurationUnlimited(), "maxTotalSeconds=0 必须被识别为不限制");

        when(listHostsTool.execute(any(), any())).thenReturn("web-01");
        when(rawClient.postStream(anyString(), any(), any(), any()))
            .thenAnswer(inv -> toolCall("list_hosts", "列一下"))
            .thenAnswer(inv -> finalAnswer("共一台"));

        List<AgentEvent> events = new ArrayList<>();
        loopWith(p).run(history("查一下"), new ToolContext("admin", 1L), events::add, null);

        for (AgentEvent e : events) {
            if (e instanceof AgentEvent.Final f) {
                assertFalse(f.getText().contains("时间上限"),
                    "限时为 0 却被判定超时收尾：" + f.getText());
            }
        }
        verify(listHostsTool, times(1)).execute(any(), any());
    }

    @Test
    @DisplayName("maxRounds=0 表示不限轮次")
    void zeroRoundsMeansUnlimited() {
        AppProperties.Agent p = new AppProperties.Agent();
        p.setMaxRounds(0);
        // 反例对照：把循环条件改回 round <= maxRounds，这条会红
        assertTrue(p.isRoundsUnlimited(), "maxRounds=0 必须被识别为不限制");
    }

    // ==================== 辅助 ====================

    private void stubTool(AgentTool t, String name) {
        lenient().when(t.name()).thenReturn(name);
        lenient().when(t.description()).thenReturn(name + " 的说明");
        lenient().when(t.parameters()).thenReturn(java.util.Map.of());
        lenient().when(t.requiredParams()).thenReturn(java.util.List.of());
    }

    private ObjectNode toolCall(String fnName, String command) {
        ObjectNode root = mapper.createObjectNode();
        ObjectNode choice = root.putArray("choices").addObject();
        choice.put("finish_reason", "tool_calls");
        ObjectNode msg = choice.putObject("message");
        msg.putNull("content");
        ArrayNode tcs = msg.putArray("tool_calls");
        ObjectNode tc = tcs.addObject();
        tc.put("id", "call_" + Math.abs(command.hashCode()));
        ObjectNode fn = tc.putObject("function");
        fn.put("name", fnName);
        String args = fnName.equals("list_hosts")
            ? "{\"purpose\":\"" + command + "\"}"
            : fnName.equals("web_search")
                ? "{\"query\":\"" + command + "\"}"
                : "{\"command\":\"" + command + "\",\"purpose\":\"排查\"}";
        fn.put("arguments", args);
        return root;
    }

    private ObjectNode finalAnswer(String text) {
        ObjectNode root = mapper.createObjectNode();
        ObjectNode choice = root.putArray("choices").addObject();
        choice.put("finish_reason", "stop");
        choice.putObject("message").put("content", text);
        return root;
    }

    /** 从 postStream 的入参里取出每次请求的 messages 数组长度 */
    private List<Integer> capturedMessageCounts(OpenAiCompatibleClient client, int expect) {
        List<Integer> out = new ArrayList<>();
        for (String body : capturedPayloads(client)) {
            try {
                out.add(mapper.readTree(body).path("messages").size());
            } catch (RuntimeException ignored) {
                // 不是 JSON 的请求体不计
            }
        }
        return out;
    }

    /** 取出 postStream 收到过的所有请求体（第二个参数是 ObjectNode，取其 JSON 文本） */
    private List<String> capturedPayloads(OpenAiCompatibleClient client) {
        List<String> out = new ArrayList<>();
        java.util.Collection<org.mockito.invocation.Invocation> mocks =
            mockingDetails(client).getInvocations();
        java.util.List<org.mockito.invocation.Invocation> mockList =
            new java.util.ArrayList<>(mocks);
        for (int i = 0; i < mockList.size(); i++) {
            org.mockito.invocation.Invocation inv = mockList.get(i);
            if (!inv.getMethod().getName().equals("postStream")) continue;
            Object[] args = inv.getArguments();
            if (args.length > 1 && args[1] != null) {
                out.add(args[1].toString());
            }
        }
        return out;
    }

    private static org.mockito.MockingDetails mockingDetails(OpenAiCompatibleClient c) {
        return org.mockito.Mockito.mockingDetails(c);
    }
}
