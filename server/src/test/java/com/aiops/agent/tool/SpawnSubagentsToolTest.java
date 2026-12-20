package com.aiops.agent.tool;
import com.aiops.agent.AgentEvent;

import com.aiops.agent.AgentLoop;
import com.aiops.agent.TaskMode;
import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.config.ExecutionConfig;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskExecutor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 子代理工具：并行、模式继承、禁止递归、任务数量上限。 */
class SpawnSubagentsToolTest {

    /**
     * 用生产环境同一份编排执行器（虚拟线程）跑子代理，
     * 这样「并行」这件事测的就是真实配置，而不是测试专用的另一套线程池。
     */
    private static final TaskExecutor EXECUTOR = new ExecutionConfig().orchestratorExecutor();

    /** 假 runner：记录收到的任务与上下文，返回固定结论。 */
    private static final class FakeRunner implements SubagentRunner {
        final List<String> roles = new CopyOnWriteArrayList<>();
        final List<String> tasks = new CopyOnWriteArrayList<>();
        final List<ToolContext> contexts = new CopyOnWriteArrayList<>();

        @Override
        public String run(String role, String task, ToolContext parent,
                          java.util.function.Consumer<AgentEvent> emit,
                          java.util.function.BooleanSupplier cancelled) {
            roles.add(role);
            tasks.add(task);
            // 真实 runner 也是这样派生子上下文；这里跟着走，才能验证模式继承
            contexts.add(parent.asSubagent(role, 4));
            return "结论：" + role + " 查完了\n证据：ok";
        }
    }

    private static Map<String, Object> args(String... roleTaskPairs) {
        List<Map<String, Object>> tasks = new ArrayList<>();
        for (int i = 0; i < roleTaskPairs.length; i += 2) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("role", roleTaskPairs[i]);
            t.put("task", roleTaskPairs[i + 1]);
            tasks.add(t);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tasks", tasks);
        return out;
    }

    @Test
    void parentCancellationInterruptsEveryBlockedChildWithoutWaitingForTaskTimeout() throws Exception {
        var started = new java.util.concurrent.CountDownLatch(2);
        var stopped = new java.util.concurrent.CountDownLatch(2);
        var finished = new java.util.concurrent.CountDownLatch(1);
        var cancelled = new AtomicBoolean();
        var error = new AtomicReference<Throwable>();
        List<AgentEvent> events = new CopyOnWriteArrayList<>();
        SubagentRunner blocked = (role, task, parent, emit, signal) -> {
            started.countDown();
            try { new java.util.concurrent.CountDownLatch(1).await(); }
            catch (InterruptedException expected) { stopped.countDown(); }
            return "中断后的旧结论";
        };
        SpawnSubagentsTool tool = new SpawnSubagentsTool(blocked, EXECUTOR);
        ToolContext ctx = new ToolContext("alice", 1L, null, TaskMode.DIAGNOSE)
            .withCancellation(cancelled::get).withEmitter(events::add);
        Thread parent = Thread.ofVirtual().start(() -> {
            try { tool.execute(args("日志", "检查日志", "网络", "检查网络"), ctx); }
            catch (Throwable failure) { error.set(failure); }
            finally { finished.countDown(); }
        });
        try {
            assertTrue(started.await(2, java.util.concurrent.TimeUnit.SECONDS));
            cancelled.set(true);
            assertTrue(stopped.await(2, java.util.concurrent.TimeUnit.SECONDS), "所有阻塞子任务都必须被中断");
            assertTrue(finished.await(2, java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(error.get() instanceof java.util.concurrent.CancellationException);
            assertFalse(events.stream().filter(e -> e instanceof AgentEvent.Subagent)
                .map(e -> (AgentEvent.Subagent) e).anyMatch(e -> "FINISHED".equals(e.getStatus())),
                "取消后不能再发出子任务假成功");
        } finally { parent.interrupt(); parent.join(1000); }
    }

    @Test
    void runsTasksInParallelAndAggregates() {
        FakeRunner runner = new FakeRunner();
        SpawnSubagentsTool tool = new SpawnSubagentsTool(runner, EXECUTOR);
        List<AgentEvent> events = new CopyOnWriteArrayList<>();
        ToolContext ctx = new ToolContext("alice", 1L, null, TaskMode.DIAGNOSE)
            .withEmitter(events::add);

        String out = tool.execute(args(
            "日志", "查 nginx 最近 10 分钟的 5xx",
            "网络", "查连接数与端口监听"), ctx);

        assertEquals(2, runner.roles.size());
        assertTrue(runner.roles.contains("日志"));
        assertTrue(runner.roles.contains("网络"));
        assertTrue(out.contains("并行子代理结果（共 2 个）"));
        assertTrue(out.contains("[日志]"));
        assertTrue(out.contains("[网络]"));
        // 每个子代理各有一条开始 + 结束事件
        long started = events.stream()
            .filter(e -> e instanceof AgentEvent.Subagent s
                && "STARTED".equals(s.getStatus())).count();
        long finished = events.stream()
            .filter(e -> e instanceof AgentEvent.Subagent s
                && "FINISHED".equals(s.getStatus())).count();
        assertEquals(2, started);
        assertEquals(2, finished);
    }

    @Test
    void subagentInheritsTaskModeSoDeployCanExecuteWithApproval() {
        FakeRunner runner = new FakeRunner();
        SpawnSubagentsTool tool = new SpawnSubagentsTool(runner, EXECUTOR);
        ToolContext deploy = new ToolContext("alice", 1L, null, TaskMode.DEPLOY);

        tool.execute(args("环境", "检查端口占用"), deploy);

        ToolContext sub = runner.contexts.get(0);
        assertEquals(TaskMode.DEPLOY, sub.taskMode(), "部署会话的子代理保持在部署模式");
        assertTrue(sub.subagent(), "必须标记为子代理，禁止再派子代理");
        assertEquals("alice", sub.operator());
    }

    @Test
    void diagnoseSubagentStaysReadOnly() {
        FakeRunner runner = new FakeRunner();
        SpawnSubagentsTool tool = new SpawnSubagentsTool(runner, EXECUTOR);
        ToolContext diagnose = new ToolContext("alice", 1L, null, TaskMode.DIAGNOSE);

        tool.execute(args("进程", "看 CPU 占用"), diagnose);

        assertEquals(TaskMode.DIAGNOSE, runner.contexts.get(0).taskMode(),
            "排查会话的子代理必须是排查模式（写操作会被护栏硬拒）");
    }

    @Test
    void refusesNestedSubagents() {
        FakeRunner runner = new FakeRunner();
        SpawnSubagentsTool tool = new SpawnSubagentsTool(runner, EXECUTOR);
        ToolContext sub = new ToolContext("alice", 1L).asSubagent("日志", 4);

        String out = tool.execute(args("网络", "再派一个"), sub);

        assertTrue(out.contains("不能再派子代理"));
        assertTrue(runner.roles.isEmpty(), "递归调用不应真正执行");
    }

    @Test
    void mapsInnerEventsToDetailSteps() {
        AgentEvent step = SpawnSubagentsTool.toStep("sa-1",
            new AgentEvent.ToolCall("c1", "exec_command", "df -h", "看磁盘", 5L, true));
        assertTrue(step instanceof AgentEvent.SubagentStep);
        AgentEvent.SubagentStep call = (AgentEvent.SubagentStep) step;
        assertEquals("sa-1", call.getSubagentId());
        assertEquals("tool_call", call.getKind());
        assertEquals("df -h", call.getCommand());
        assertEquals(5L, call.getHostId());

        AgentEvent step2 = SpawnSubagentsTool.toStep("sa-1",
            new AgentEvent.ToolResult("c1", "exec_command", 0, true, 120,
                "Filesystem...", "", null));
        AgentEvent.SubagentStep res = (AgentEvent.SubagentStep) step2;
        assertEquals("tool_result", res.getKind());
        assertTrue(res.getText().contains("Filesystem"));
        assertEquals(120, res.getDurationMs());

        AgentEvent step3 = SpawnSubagentsTool.toStep("sa-1",
            new AgentEvent.AssistantText("正在检查"));
        assertEquals("text", ((AgentEvent.SubagentStep) step3).getKind());

        // Final 之类的事件不进入详情
        assertEquals(null, SpawnSubagentsTool.toStep("sa-1",
            new AgentEvent.Final("done", 1, 10, null)));
    }

    @Test
    void parametersArePropertyMapNotFullSchema() {
        // AgentLoop 会把 parameters() 的每一项挂到 properties 下，自己再补 type/required。
        // 如果这里返回完整 schema，最终会变成 properties.type = "object"，模型直接 400。
        Map<String, Object> p = new SpawnSubagentsTool(new FakeRunner(), EXECUTOR).parameters();
        assertTrue(p.containsKey("tasks"));
        assertFalse(p.containsKey("type"));
        assertFalse(p.containsKey("properties"));
        @SuppressWarnings("unchecked")
        Map<String, Object> tasks = (Map<String, Object>) p.get("tasks");
        assertEquals("array", tasks.get("type"));
        assertEquals(4, tasks.get("maxItems"));
    }

    @Test
    void capsAtFourTasks() {
        FakeRunner runner = new FakeRunner();
        SpawnSubagentsTool tool = new SpawnSubagentsTool(runner, EXECUTOR);

        String out = tool.execute(args(
            "a", "1", "b", "2", "c", "3", "d", "4", "e", "5"),
            new ToolContext("alice", 1L));

        assertEquals(4, runner.roles.size());
        assertFalse(out.contains("[e]"));
    }

    @Test
    void parentCancellationReachesAnAlreadyStartedSubagent() throws Exception {
        AtomicBoolean stopped = new AtomicBoolean();
        AtomicBoolean childStopped = new AtomicBoolean();
        var observed = new java.util.concurrent.CountDownLatch(1);
        SubagentRunner runner = (role, task, parent, emit, cancelled) -> {
            stopped.set(true);
            childStopped.set(cancelled.getAsBoolean());
            observed.countDown();
            return "已停止";
        };

        try {
            new SpawnSubagentsTool(runner, EXECUTOR).execute(args("日志", "看日志"),
                new ToolContext("alice", 1L).withCancellation(stopped::get));
        } catch (java.util.concurrent.CancellationException expected) {
            // 父线程先观察到取消时直接传播取消；子线程仍必须收到同一个信号。
        }

        assertTrue(observed.await(1, java.util.concurrent.TimeUnit.SECONDS));
        assertTrue(childStopped.get(), "子代理必须读取主任务的取消信号，不能只等150秒截止");
    }

    @Test
    void cancelledSubagentIsNotReportedAsSuccess() {
        // 已取消的父任务不应继续调度，更不能把“已停止”当成成功结论。
        AtomicBoolean invoked = new AtomicBoolean();
        SubagentRunner runner = (role, task, parent, emit, cancelled) -> {
            invoked.set(true);
            return "已按你的要求停下来。需要的话我可以接着查。";
        };
        List<AgentEvent> events = new CopyOnWriteArrayList<>();
        ToolContext ctx = new ToolContext("alice", 1L)
            .withCancellation(() -> true)
            .withEmitter(events::add);

        assertThrows(java.util.concurrent.CancellationException.class,
            () -> new SpawnSubagentsTool(runner, EXECUTOR).execute(args("日志", "看日志"), ctx));
        assertFalse(invoked.get(), "调度前已取消时，一个子任务也不能启动");
        assertTrue(events.isEmpty(), "不能发布虚假的子任务开始或成功事件");
    }

    @Test
    void runsMoreThanFourSubagentsConcurrently() throws Exception {
        // 固定 4 线程池时，第 5 个任务永远进不来，这个用例会超时失败。
        java.util.concurrent.CountDownLatch allStarted =
            new java.util.concurrent.CountDownLatch(8);
        java.util.concurrent.atomic.AtomicInteger running =
            new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger peak =
            new java.util.concurrent.atomic.AtomicInteger();
        SubagentRunner runner = (role, task, parent, emit, cancelled) -> {
            int now = running.incrementAndGet();
            peak.accumulateAndGet(now, Math::max);
            allStarted.countDown();
            try {
                allStarted.await(3, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            running.decrementAndGet();
            return "结论：" + role;
        };
        com.aiops.llm.LlmConfigService cfg = org.mockito.Mockito.mock(
            com.aiops.llm.LlmConfigService.class);
        org.mockito.Mockito.when(cfg.subagentsDepth()).thenReturn(0);
        org.mockito.Mockito.when(cfg.subagentsMax()).thenReturn(8);
        org.mockito.Mockito.when(cfg.subagentsAutoModel()).thenReturn(false);
        org.mockito.Mockito.when(cfg.subagentsModel()).thenReturn("");

        SpawnSubagentsTool tool = new SpawnSubagentsTool(runner, EXECUTOR);
        tool.setLlmConfig(cfg);
        String out = tool.execute(args(
            "a", "1", "b", "2", "c", "3", "d", "4",
            "e", "5", "f", "6", "g", "7", "h", "8"),
            new ToolContext("alice", 1L, null, TaskMode.DIAGNOSE));

        assertEquals(8, peak.get(), "8 个子代理必须能同时跑起来，不能卡在 4 条线程上");
        assertTrue(out.contains("共 8 个"));
    }

    @Test
    void subagentWorkerSharesTheParentExecutionBudget() {
        AtomicReference<com.aiops.common.ExecutionBudget> observed = new AtomicReference<>();
        SubagentRunner runner = (role, task, parent, emit, cancelled) -> {
            observed.set(com.aiops.common.ExecutionBudget.capture());
            return "ok";
        };
        try (var budget = new com.aiops.common.ExecutionBudget(30)) {
            new SpawnSubagentsTool(runner, EXECUTOR).execute(args("日志", "看日志"), new ToolContext("alice", 1L));
            assertEquals(budget, observed.get(), "工作线程沿用原截止时间，不能重新获得完整时长");
        }
    }

    @Test
    void autoModelUsesTaskModelWhenAllowedOtherwiseRotates() {
        Map<String, String> used = new java.util.concurrent.ConcurrentHashMap<>();
        SubagentRunner runner = (role, task, parent, emit, cancelled) -> {
            used.put(role, com.aiops.llm.LlmModelContext.get());
            return "结论：" + role;
        };
        com.aiops.llm.LlmConfigService cfg = org.mockito.Mockito.mock(
            com.aiops.llm.LlmConfigService.class);
        org.mockito.Mockito.when(cfg.subagentsDepth()).thenReturn(0);
        org.mockito.Mockito.when(cfg.subagentsMax()).thenReturn(4);
        org.mockito.Mockito.when(cfg.subagentsModel()).thenReturn("");
        org.mockito.Mockito.when(cfg.subagentsAutoModel()).thenReturn(true);
        org.mockito.Mockito.when(cfg.subagentsModels())
            .thenReturn(List.of("a-model", "b-model"));

        SpawnSubagentsTool tool = new SpawnSubagentsTool(runner, EXECUTOR);
        tool.setLlmConfig(cfg);
        Map<String, Object> way = args("日志", "查日志", "网络", "查网络");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> tasks = (List<Map<String, Object>>) way.get("tasks");
        tasks.get(1).put("model", "b-model");

        tool.execute(way, new ToolContext("alice", 1L, null, TaskMode.DIAGNOSE));

        assertEquals("a-model", used.get("日志"), "没指定就按授权列表轮转");
        assertEquals("b-model", used.get("网络"), "指定且在授权列表里就用指定的模型");
    }

    @Test
    void autoModelFallsBackWhenTaskModelNotAllowed() {
        Map<String, String> used = new java.util.concurrent.ConcurrentHashMap<>();
        SubagentRunner runner = (role, task, parent, emit, cancelled) -> {
            used.put(role, com.aiops.llm.LlmModelContext.get());
            return "结论：" + role;
        };
        com.aiops.llm.LlmConfigService cfg = org.mockito.Mockito.mock(
            com.aiops.llm.LlmConfigService.class);
        org.mockito.Mockito.when(cfg.subagentsDepth()).thenReturn(0);
        org.mockito.Mockito.when(cfg.subagentsMax()).thenReturn(4);
        org.mockito.Mockito.when(cfg.subagentsAutoModel()).thenReturn(true);
        org.mockito.Mockito.when(cfg.subagentsModels()).thenReturn(List.of("a-model"));

        SpawnSubagentsTool tool = new SpawnSubagentsTool(runner, EXECUTOR);
        tool.setLlmConfig(cfg);
        Map<String, Object> way = args("日志", "查日志");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> tasks = (List<Map<String, Object>>) way.get("tasks");
        tasks.get(0).put("model", "not-allowed");

        tool.execute(way, new ToolContext("alice", 1L, null, TaskMode.DIAGNOSE));

        assertEquals("a-model", used.get("日志"), "越权的模型名不能生效，退回授权列表");
    }

    @Test
    void fixedModelUsedWhenAutoModelOff() {
        Map<String, String> used = new java.util.concurrent.ConcurrentHashMap<>();
        SubagentRunner runner = (role, task, parent, emit, cancelled) -> {
            used.put(role, com.aiops.llm.LlmModelContext.get());
            return "结论：" + role;
        };
        com.aiops.llm.LlmConfigService cfg = org.mockito.Mockito.mock(
            com.aiops.llm.LlmConfigService.class);
        org.mockito.Mockito.when(cfg.subagentsDepth()).thenReturn(0);
        org.mockito.Mockito.when(cfg.subagentsMax()).thenReturn(4);
        org.mockito.Mockito.when(cfg.subagentsAutoModel()).thenReturn(false);
        org.mockito.Mockito.when(cfg.subagentsModel()).thenReturn("fixed-model");
        org.mockito.Mockito.when(cfg.subagentsModels()).thenReturn(List.of("a-model"));

        SpawnSubagentsTool tool = new SpawnSubagentsTool(runner, EXECUTOR);
        tool.setLlmConfig(cfg);
        tool.execute(args("日志", "查日志", "网络", "查网络"),
            new ToolContext("alice", 1L, null, TaskMode.DIAGNOSE));

        assertEquals("fixed-model", used.get("日志"));
        assertEquals("fixed-model", used.get("网络"), "关掉自动选模型后所有子代理统一用配置里的模型");
    }
}
