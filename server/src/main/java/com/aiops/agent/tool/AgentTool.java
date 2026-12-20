package com.aiops.agent.tool;
import com.aiops.agent.AgentEvent;

import com.aiops.agent.TaskMode;
import com.aiops.audit.CommandAudit;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
/** Agent 能调用的工具的接口：每个工具都要说明自己叫什么、要什么参数、是不是只读。 */
public interface AgentTool {
    default boolean supports(TaskMode mode, ToolContext ctx) { return mode != TaskMode.MATERIAL; }

    default int order() { return 100; }

    String name();

    String description();

    Map<String, Object> parameters();

    List<String> requiredParams();

    boolean readOnly();

    /**
     * 防打转去重键。同一次 run 内出现相同的键会被拦下并回一段提示。
     *
     * <p>默认按工具名去重，适用于「只该查一次」的无参工具（如 list_hosts）。
     * 参数不同的调用属于正当重试（如换关键词再搜一次），必须排除参数才不会被误伤。
     */
    default String guardKey(Map<String, Object> args) {
        return name() + "::";
    }

    String execute(Map<String, Object> args, ToolContext ctx);

    /**
     * 工具执行时的上下文：谁在下令、默认目标是哪台机器。
     *
     * <p>record：字段不可变、自动生成访问器与 equals/hashCode/toString。
     * 空值兜底（taskMode / auditSource）在紧凑构造器里完成，所有构造路径行为一致。
     */
    record ToolContext(
        String operator,
        Long defaultHostId,
        /** 非空表示本次排查被限定在这些主机内（业务对象模式）。 */
        Set<Long> hostScope,
        /** 本次会话的任务定位：排查或部署。 */
        TaskMode taskMode,
        /**
         * 是否只是专家会诊阶段的只读补查。
         *
         * <p>会诊在部署会话里也强制按只读判定，但被拦时的提示必须说"会诊阶段只补查"，
         * 不能说"当前是排查模式" —— 否则专家会把这句话当成证据写进结论，
         * 用户看到的就是"部署任务却说自己在排查模式"。
         */
        boolean consultationOnly,
        /**
         * 本次执行的审计来源：人工诊断记 AGENT、AI 巡检记 INSPECT。
         *
         * <p>巡检无人值守，和「有人坐在屏幕前点诊断」是两件事；
         * 审计表里混成同一个来源，管理台就分不清深夜自动排查与人工操作。
         */
        String auditSource,
        /** 是否是主智能体派出的子代理。 */
        boolean subagent,
        /** 子代理递归深度：主智能体为 0，子代理每派生一层 +1。 */
        int subagentDepth,
        /** 子代理的角色名，用于界面展示与审计说明。 */
        String subagentRole,
        /** 子代理的轮次上限；null 表示沿用全局配置。 */
        Integer maxRounds,
        /** 把事件推给前端（只有 AgentLoop 运行时才注入）。 */
        java.util.function.Consumer<com.aiops.agent.AgentEvent> emitter,
        /** 主智能体的审批回调；子代理执行变更时复用同一条审批链。 */
        com.aiops.agent.AgentLoop.ApprovalHandler approver,
        /** 同一任务及其子代理共享的停止信号。 */
        BooleanSupplier cancellation,
        /** 当前会话 ID：附件工具据此限定只能读本会话的附件。 */
        Long sessionId,
        /** 仅显式开启专家协作的会话允许派生子代理。 */
        boolean expertSession) {

        public ToolContext {
            taskMode = taskMode == null ? TaskMode.DIAGNOSE : taskMode;
            auditSource = auditSource == null || auditSource.isBlank()
                ? CommandAudit.SOURCE_AGENT : auditSource;
        }

        public ToolContext(String operator, Long defaultHostId) {
            this(operator, defaultHostId, null, TaskMode.DIAGNOSE);
        }

        public ToolContext(String operator, Long defaultHostId, Set<Long> hostScope) {
            this(operator, defaultHostId, hostScope, TaskMode.DIAGNOSE);
        }

        public ToolContext(String operator, Long defaultHostId, Set<Long> hostScope,
                           TaskMode taskMode) {
            this(operator, defaultHostId, hostScope, taskMode, false, CommandAudit.SOURCE_AGENT,
                false, 0, null, null, null, null, null, null, false);
        }

        public ToolContext(String operator, Long defaultHostId, Set<Long> hostScope,
                           TaskMode taskMode, boolean consultationOnly, String auditSource) {
            this(operator, defaultHostId, hostScope, taskMode, consultationOnly, auditSource,
                false, 0, null, null, null, null, null, null, false);
        }

        /** 注入事件回调（AgentLoop 每次 run 时调用）。 */
        public ToolContext withEmitter(
            java.util.function.Consumer<com.aiops.agent.AgentEvent> emitter) {
            return new ToolContext(operator, defaultHostId, hostScope, taskMode, consultationOnly,
                auditSource, subagent, subagentDepth, subagentRole, maxRounds, emitter, approver,
                cancellation, sessionId, expertSession);
        }

        /** 注入审批回调（AgentLoop 每次 run 时调用）。 */
        public ToolContext withApprover(com.aiops.agent.AgentLoop.ApprovalHandler approver) {
            return new ToolContext(operator, defaultHostId, hostScope, taskMode, consultationOnly,
                auditSource, subagent, subagentDepth, subagentRole, maxRounds, emitter, approver,
                cancellation, sessionId, expertSession);
        }

        public ToolContext withCancellation(BooleanSupplier cancellation) {
            return new ToolContext(operator, defaultHostId, hostScope, taskMode, consultationOnly,
                auditSource, subagent, subagentDepth, subagentRole, maxRounds, emitter, approver,
                cancellation, sessionId, expertSession);
        }

        /** 绑定当前会话：附件工具只能读本会话的附件。 */
        public ToolContext withSessionId(Long id) {
            return withSession(id, false);
        }

        public ToolContext withSession(Long id, boolean expertSession) {
            return new ToolContext(operator, defaultHostId, hostScope, taskMode, consultationOnly,
                auditSource, subagent, subagentDepth, subagentRole, maxRounds,
                emitter, approver, cancellation, id, expertSession);
        }

        public boolean cancelled() {
            return Thread.currentThread().isInterrupted()
                || (cancellation != null && cancellation.getAsBoolean());
        }

        /**
         * 派生一个子代理上下文。
         *
         * <p>任务模式保持不变：排查会话的子代理只读（护栏按 DIAGNOSE 硬拒写操作），
         * 部署会话的子代理可以执行变更，但必须走和主智能体相同的审批链。
         */
        public ToolContext asSubagent(String role, int rounds) {
            return new ToolContext(operator, defaultHostId, hostScope, taskMode, false,
                auditSource, true, subagentDepth + 1, role, rounds, emitter, approver,
                cancellation, sessionId, expertSession);
        }

        /** 向前端推一条事件；没有注入回调时静默忽略（单测场景）。 */
        public void emit(com.aiops.agent.AgentEvent event) {
            if (emitter != null && event != null) {
                emitter.accept(event);
            }
        }

        /** 没有范围限制时恒为 true；有范围时主机必须在范围内。 */
        public boolean isHostAllowed(Long hostId) {
            if (hostScope != null) return hostId != null && hostScope.contains(hostId);
            return taskMode != TaskMode.DIAGNOSE || defaultHostId == null || defaultHostId.equals(hostId);
        }

        public Long resolveHostId(Map<String, Object> args) {
            Object v = args == null ? null : args.get("hostId");
            if (v instanceof Number) {
                return ((Number) v).longValue();
            }
            if (v instanceof String && !((String) v).isBlank()) {
                try {
                    return Long.parseLong(((String) v).trim());
                } catch (NumberFormatException ignored) {
                }
            }
            return defaultHostId;
        }

        public static String str(Map<String, Object> args, String key) {
            Object v = args == null ? null : args.get(key);
            return v == null ? null : String.valueOf(v);
        }
    }
}
