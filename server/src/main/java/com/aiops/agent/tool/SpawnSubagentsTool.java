package com.aiops.agent.tool;
import com.aiops.agent.AgentEvent;

import com.aiops.agent.AgentLoop;
import com.aiops.llm.LlmThinkingContext;
import com.aiops.llm.LlmUserContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * 派出一组子代理并行排查。
 *
 * <p>典型用法：主智能体发现故障可能同时涉及日志、网络、进程、磁盘，
 * 就一次派 3 个子代理各查一块，自己等结果汇总，而不是串行地一条条敲命令。
 *
 * <p>权限按任务模式区分（这是安全边界，不是可选项）：
 * <ul>
 *   <li>排查模式：子代理只读，护栏对任何写操作硬拒；</li>
 *   <li>部署模式：子代理可以执行变更，但每条都要走主智能体同一条人工审批链。</li>
 * </ul>
 * 子代理不能再派子代理，避免递归与成本失控。
 */
@Component
public class SpawnSubagentsTool implements AgentTool {

    public static final String NAME = "spawn_subagents";

    private static final Logger log = LoggerFactory.getLogger(SpawnSubagentsTool.class);
    private static final int MAX_TASKS = 4;
    private static final int MAX_TASK_CHARS = 500;
    private static final int MAX_RESULT_CHARS = 6000;
    private static final int MAX_UI_SUMMARY_CHARS = 2000;
    /**
     * 每个子代理各自的总时限：从它「真正开始跑」起算。
     * 排队等待的时间不算在里面，否则并发一高，任务一启动就已经过期。
     */
    private static final long TOTAL_TIMEOUT_MS = 150_000;

    private final SubagentRunner runner;

    /**
     * 子代理在编排线程池上并行跑，不另开一套线程池。
     *
     * <p>编排池（{@code orchestratorExecutor}）用的是虚拟线程：子代理会阻塞在 SSH 与人工审批上，
     * 虚拟线程被阻塞时不占平台线程，一批子代理全在等审批也不会把平台线程耗光。
     * 并发上限由运行服务的 Semaphore（maxConcurrentRuns）兜底，不依赖线程池大小。
     */
    private final TaskExecutor executor;

    /** 可选注入：单测装配时不带配置，按默认值跑。 */
    private com.aiops.llm.LlmConfigService llmConfig;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setLlmConfig(com.aiops.llm.LlmConfigService llmConfig) {
        this.llmConfig = llmConfig;
    }

    public SpawnSubagentsTool(SubagentRunner runner,
                              @Qualifier("orchestratorExecutor") TaskExecutor executor) {
        this.runner = runner;
        this.executor = executor;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        int max = llmConfig == null ? MAX_TASKS : llmConfig.subagentsMax();
        return "并行派出 1-" + max + " 个调查子代理，让它们各自独立排查一个方向，再把结论汇总给你。"
            + "适用：故障可能同时涉及日志、网络、进程、磁盘、配置等多个方向，"
            + "而且这些检查彼此独立、可以同时进行。"
            + "不适用：一两条命令就能看清的问题；或子任务之间强依赖、必须边看边决定下一步。"
            + "排查模式下子代理只能只读；部署模式下子代理执行变更同样要用户逐条审批。"
            + "子代理看不到主对话，任务描述必须自带足够上下文。";
    }

    @Override
    public Map<String, Object> parameters() {
        Map<String, Object> taskItem = new LinkedHashMap<>();
        taskItem.put("type", "object");
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("role", Map.of(
            "type", "string",
            "description", "排查方向，例如：日志、网络、进程、磁盘、配置、安全"));
        props.put("task", Map.of(
            "type", "string",
            "description", "具体要查什么，必须自带上下文（目标主机、时间范围、现象）"));
        List<String> allowed = llmConfig == null ? List.of() : llmConfig.subagentsModels();
        if (llmConfig != null && llmConfig.subagentsAutoModel() && !allowed.isEmpty()) {
            props.put("model", Map.of(
                "type", "string",
                "description", "这个子任务用的模型，只能从授权列表里挑："
                    + String.join(" / ", allowed) + "；不填则自动分配"));
        }
        taskItem.put("properties", props);
        taskItem.put("required", List.of("role", "task"));

        Map<String, Object> tasks = new LinkedHashMap<>();
        tasks.put("type", "array");
        tasks.put("description", "要并行执行的子任务，最多 "
            + (llmConfig == null ? MAX_TASKS : llmConfig.subagentsMax()) + " 个");
        tasks.put("items", taskItem);
        tasks.put("minItems", 1);
        tasks.put("maxItems", llmConfig == null ? MAX_TASKS : llmConfig.subagentsMax());

        // 约定：parameters() 只返回「属性表」，AgentLoop 会自己补 type/properties/required
        return Map.of("tasks", tasks);
    }

    @Override
    public List<String> requiredParams() {
        return List.of("tasks");
    }

    @Override
    public boolean readOnly() {
        // 排查模式下子代理只读，部署模式下可能触发审批执行，因此不能宣称只读
        return false;
    }

    @Override
    public String guardKey(Map<String, Object> args) {
        return NAME + "::" + String.valueOf(args == null ? null : args.get("tasks"));
    }

    @Override
    public String execute(Map<String, Object> args, ToolContext ctx) {
        if (ctx.cancelled()) throw new java.util.concurrent.CancellationException("任务已停止");
        int maxDepth = llmConfig == null ? 0 : llmConfig.subagentsDepth();
        if (ctx.subagentDepth() > maxDepth) {
            return "子代理的递归层级已达上限（" + maxDepth
                + " 层），不能再派子代理。请自己完成这次调查，或把建议交回主智能体。";
        }

        int maxTasks = llmConfig == null ? MAX_TASKS : llmConfig.subagentsMax();
        List<TaskSpec> tasks = parseTasks(args, maxTasks);
        if (tasks.isEmpty()) {
            return "没有可执行的子任务：tasks 必须是 1-" + maxTasks
                + " 个包含 role 和 task 的对象。";
        }

        // 每个任务各自从「真正开始跑」时计时：排队等待的时间不能吃掉 150 秒预算。
        AtomicLongArray startedAtMs = new AtomicLongArray(tasks.size());
        String batch = Long.toString(System.nanoTime(), 36);
        LlmUserContext.Identity identity = LlmUserContext.current();
        String thinking = LlmThinkingContext.get();
        String subModel = llmConfig == null ? "" : llmConfig.subagentsModel();
        List<String> allowedModels = llmConfig == null ? List.of() : llmConfig.subagentsModels();
        boolean autoModel = llmConfig != null && llmConfig.subagentsAutoModel();

        List<FutureTask<SubResult>> futures = new ArrayList<>();
        // 主线程当前的计划授权标志；每个子代理任务都要把它带进线程池
        java.util.concurrent.atomic.AtomicBoolean planFlag = com.aiops.agent.PlanApproval.current();
        com.aiops.common.ExecutionBudget parentBudget = com.aiops.common.ExecutionBudget.capture();
        for (int i = 0; i < tasks.size(); i++) {
            if (ctx.cancelled()) { futures.forEach(f -> f.cancel(true)); throw new java.util.concurrent.CancellationException("任务已停止"); }
            TaskSpec spec = tasks.get(i);
            String id = "sa-" + batch + "-" + i;
            final int slot = i;
            ctx.emit(new AgentEvent.Subagent(id, spec.role(), spec.task(),
                "STARTED", null, null, 0));

            FutureTask<SubResult> future = new FutureTask<>(() -> {
                long startedAt = System.currentTimeMillis();
                startedAtMs.set(slot, startedAt);
                long taskDeadline = startedAt + TOTAL_TIMEOUT_MS;
                AtomicBoolean stoppedByLimit = new AtomicBoolean();
                LlmUserContext.Identity prevIdentity = LlmUserContext.current();
                String prevThinking = LlmThinkingContext.get();
                String prevModel = com.aiops.llm.LlmModelContext.get();
                LlmUserContext.restore(identity);
                LlmThinkingContext.set(thinking);
                com.aiops.llm.LlmModelContext.set(
                    taskModelOf(spec, slot, subModel, autoModel, allowedModels));
                // 线程池不会继承 ThreadLocal：把主线程的计划授权标志显式带进来，
                // 否则用户批准了计划，子代理的普通写操作仍然逐条弹审批。
                java.util.concurrent.atomic.AtomicBoolean prevPlan = com.aiops.agent.PlanApproval.current();
                com.aiops.agent.PlanApproval.bind(planFlag);
                try (var budget = com.aiops.common.ExecutionBudget.inherit(parentBudget)) {
                    String out = runner.run(spec.role(), spec.task(), ctx, ev -> {
                        if (ctx.cancelled()) return;
                        // 审批请求必须原样放出去：前端要弹确认框
                        if (ev instanceof AgentEvent.ApprovalNeeded) {
                            ctx.emit(ev);
                        }
                        // 其余步骤只发给「子代理详情」，不混进主对话
                        AgentEvent step = toStep(id, ev);
                        if (step != null) {
                            ctx.emit(step);
                        }
                    }, () -> {
                        boolean stop = ctx.cancelled()
                            || System.currentTimeMillis() > taskDeadline
                            || com.aiops.common.ExecutionBudget.expired();
                        if (stop) {
                            stoppedByLimit.set(true);
                        }
                        return stop;
                    });

                    String text = out == null ? "" : out.trim();
                    // 父上下文取消时，AgentLoop 会先读继承来的取消信号并短路，
                    // 工具传进去的回调可能一次都不会被调用，所以还要看 ctx.cancelled()。
                    boolean stopped = stoppedByLimit.get() || ctx.cancelled();
                    // 被 deadline/取消截断时，AgentLoop 也会返回一句非空的「停下来」文案；
                    // 只判非空会把它当成结论，主智能体就会把假成功汇总给用户。
                    boolean ok = !text.isBlank() && !stopped;
                    String summary = !text.isBlank() ? cap(text, MAX_UI_SUMMARY_CHARS)
                        : (stopped ? "子代理超时或已取消" : "子代理没有给出结论");
                    String error = ok ? null
                        : (stopped ? "超时或已取消，结论不完整" : "没有产出");
                    if (!ctx.cancelled()) ctx.emit(new AgentEvent.Subagent(id, spec.role(), spec.task(),
                        ok ? "FINISHED" : "FAILED", summary, error, System.currentTimeMillis() - startedAt));
                    return new SubResult(spec.role(), spec.task(), ok, text, error,
                        System.currentTimeMillis() - startedAt);
                } catch (RuntimeException e) {
                    String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                    if (!ctx.cancelled()) log.warn("子代理「{}」执行失败：{}", spec.role(), msg);
                    if (!ctx.cancelled()) ctx.emit(new AgentEvent.Subagent(id, spec.role(), spec.task(),
                        "FAILED", null, msg, System.currentTimeMillis() - startedAt));
                    return new SubResult(spec.role(), spec.task(), false, "", msg,
                        System.currentTimeMillis() - startedAt);
                } finally {
                    LlmUserContext.restore(prevIdentity);
                    LlmThinkingContext.set(prevThinking);
                    com.aiops.llm.LlmModelContext.set(prevModel);
                    // 还原线程池线程原来的绑定，避免污染下一个复用的任务
                    if (prevPlan != null) {
                        com.aiops.agent.PlanApproval.bind(prevPlan);
                    } else {
                        com.aiops.agent.PlanApproval.unbind();
                    }
                }
            });
            futures.add(future);
            try { executor.execute(future); }
            catch (RuntimeException e) { futures.forEach(f -> f.cancel(true)); throw e; }
        }

        List<SubResult> results = new ArrayList<>();
        for (int i = 0; i < futures.size(); i++) {
            long started = startedAtMs.get(i);
            // 按「这个任务自己的开始时间」算等待上限；还没启动的给整批兜底时长。
            long waitMs = started <= 0
                ? TOTAL_TIMEOUT_MS + 10_000
                : Math.max(1_000L, started + TOTAL_TIMEOUT_MS + 10_000
                    - System.currentTimeMillis());
            try {
                long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMs);
                while (true) {
                    if (ctx.cancelled()) {
                        futures.forEach(f -> f.cancel(true));
                        throw new java.util.concurrent.CancellationException("任务已停止，子代理已取消");
                    }
                    try {
                        long remaining = deadline - System.nanoTime();
                        if (remaining <= 0) throw new java.util.concurrent.TimeoutException();
                        results.add(futures.get(i).get(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS));
                        break;
                    } catch (java.util.concurrent.TimeoutException e) {
                        if (System.nanoTime() >= deadline) throw e;
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                futures.forEach(f -> f.cancel(true));
                throw new java.util.concurrent.CancellationException("任务已停止，子代理已取消");
            } catch (java.util.concurrent.CancellationException e) {
                futures.forEach(f -> f.cancel(true));
                throw e;
            } catch (Exception e) {
                // 超时后必须取消：还在排队或运行的任务如果不取消，
                // 会在这一轮早已收尾、SSE 都已关闭之后继续向一个没人看的流推事件。
                // FutureTask.cancel(true) 会实际中断执行线程，SSH/HTTP随之关闭。
                futures.get(i).cancel(true);
                results.add(new SubResult("未知", "未完成", false, "",
                    "子代理超时或中断：" + e.getMessage(), 0));
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("并行子代理结果（共 ").append(results.size()).append(" 个）：\n");
        for (int i = 0; i < results.size(); i++) {
            SubResult r = results.get(i);
            sb.append("\n### ").append(i + 1).append(". [").append(r.role()).append("] ")
                .append(r.task()).append('\n');
            if (r.ok()) {
                sb.append(cap(r.text(), MAX_RESULT_CHARS)).append('\n');
            } else {
                sb.append("（失败：").append(r.error()).append("）\n");
                if (r.text() != null && !r.text().isBlank()) {
                    sb.append("已完成部分：\n").append(cap(r.text(), MAX_RESULT_CHARS)).append('\n');
                }
            }
        }
        sb.append("\n请综合以上结果自行判断；子代理的结论只是证据，"
            + "关键结论最好再亲自复核一次。");
        return sb.toString();
    }

    /** 把子代理内部事件映射成前端「子代理详情」里的一步；未识别的返回 null。 */
    static AgentEvent toStep(String id, AgentEvent ev) {
        if (ev instanceof AgentEvent.ToolCall c) {
            return new AgentEvent.SubagentStep(id, "tool_call",
                c.getCommand(), c.getPurpose(), null, null, null, 0, c.getHostId());
        }
        if (ev instanceof AgentEvent.ToolResult r) {
            StringBuilder text = new StringBuilder();
            if (r.getStdout() != null && !r.getStdout().isBlank()) {
                text.append(r.getStdout());
            }
            if (r.getStderr() != null && !r.getStderr().isBlank()) {
                if (text.length() > 0) {
                    text.append("\n[stderr]\n");
                }
                text.append(r.getStderr());
            }
            if (r.getErrorMessage() != null && !r.getErrorMessage().isBlank()) {
                if (text.length() > 0) {
                    text.append('\n');
                }
                text.append(r.getErrorMessage());
            }
            return new AgentEvent.SubagentStep(id, "tool_result", null, null,
                cap(text.toString(), 1500), r.isOk(), r.getExitCode(), r.getDurationMs(), null);
        }
        if (ev instanceof AgentEvent.AssistantText t) {
            return new AgentEvent.SubagentStep(id, "text", null, null,
                cap(t.getText(), 3000), null, null, 0, null);
        }
        if (ev instanceof AgentEvent.Reasoning t) {
            return new AgentEvent.SubagentStep(id, "reasoning", null, null,
                cap(t.getText(), 1500), null, null, 0, null);
        }
        if (ev instanceof AgentEvent.ApprovalNeeded a) {
            return new AgentEvent.SubagentStep(id, "approval", a.getCommand(), null,
                a.getReason(), null, null, 0, a.getHostId());
        }
        // 每轮用量：前端按子代理累计，展示成 “12.3K tok”
        if (ev instanceof AgentEvent.Usage u) {
            int tokens = u.getUsage().promptTokens() + u.getUsage().completionTokens();
            return new AgentEvent.SubagentStep(id, "usage", null, null,
                String.valueOf(tokens), null, null, 0, null);
        }
        return null;
    }

    private static List<TaskSpec> parseTasks(Map<String, Object> args, int maxTasks) {
        List<TaskSpec> out = new ArrayList<>();
        Object raw = args == null ? null : args.get("tasks");
        if (!(raw instanceof List<?> list)) {
            return out;
        }
        for (Object item : list) {
            if (out.size() >= maxTasks || !(item instanceof Map<?, ?> map)) {
                continue;
            }
            String role = trim(map.get("role"));
            String task = trim(map.get("task"));
            if (role.isEmpty() || task.isEmpty()) {
                continue;
            }
            if (role.length() > 40) {
                role = role.substring(0, 40);
            }
            if (task.length() > MAX_TASK_CHARS) {
                task = task.substring(0, MAX_TASK_CHARS);
            }
            String model = trim(map.get("model"));
            if (model.length() > 120) {
                model = model.substring(0, 120);
            }
            out.add(new TaskSpec(role, task, model.isEmpty() ? null : model));
        }
        return out;
    }

    private static String trim(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }

    private static String cap(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max) + "\n…（已截断）";
    }

    /** 子任务用哪个模型：开了「允许 Agent 选模型」就在授权列表里按任务指定、否则轮转；关着就用固定配置。 */
    private static String taskModelOf(TaskSpec spec, int index, String fixed,
                                      boolean autoModel, List<String> allowed) {
        if (!autoModel || allowed.isEmpty()) {
            return fixed;
        }
        String want = spec == null ? null : spec.model();
        if (want != null && allowed.contains(want)) {
            return want;
        }
        return allowed.get(index % allowed.size());
    }

    private record TaskSpec(String role, String task, String model) {
    }

    private record SubResult(String role, String task, boolean ok, String text,
                             String error, long durationMs) {
    }
}
