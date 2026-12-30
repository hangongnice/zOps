package com.aiops.agent;

import lombok.Getter;

import com.aiops.agent.UsageStat;

import java.util.List;

/**
 * Agent 主循环推给调用方的事件。
 *
 * <p>全部是纯数据载体：只带字段和 getter，不引用循环内部状态，所以能从 AgentLoop 里搬出来。
 * 搬走之前它们以嵌套类型的形式住在 AgentLoop 内，一个文件承载 18 个类型。
 */
public interface AgentEvent {

    record MaterialSource(String kind, Long hostId, Long instanceId, String database, String engine,
                          String device, Long clusterId, Long caseId, String namespace, String name, String uid) implements AgentEvent {
        public MaterialSource(String kind, Long hostId, Long instanceId, String database, String engine, String device) {
            this(kind, hostId, instanceId, database, engine, device, null, null, null, null, null);
        }
    }
    record KubeEvidenceScope(List<Long> evidenceIds) implements AgentEvent {}

    class AssistantText implements AgentEvent {
        @Getter
        private final String text;

        public AssistantText(String text) {
            this.text = text;
        }
    }

    /**
     * 无人值守巡检里替用户做的自动选择。前端展示一行系统说明，
     * 避免用户回看会话时以为 AI 卡住了。
     */
    class AutoChoice implements AgentEvent {
        @Getter
        private final String text;

        public AutoChoice(String text) {
            this.text = text;
        }
    }

    class Reasoning implements AgentEvent {
        @Getter
        private final String text;

        public Reasoning(String text) {
            this.text = text;
        }
    }

    class Report implements AgentEvent {
        @Getter
        private Long hostId;
        public void setHostId(Long value) { hostId = value; }
        @Getter
        private Long reportId;
        public void setReportId(Long id) { reportId = id; }
        @Getter
        private final String severity;
        @Getter
        private final String rootCause;
        @Getter
        private final String evidence;
        @Getter
        private final String fixCommand;
        @Getter
        private final String verify;
        String verifyExpected;
        public String getVerifyExpected() { return verifyExpected; }
        @Getter
        private final boolean fixExecuted;
        @Getter
        private final List<String> options;
        @Getter
        private final String recommend;

        public Report(String severity, String rootCause, String evidence,
                      String fixCommand, String verify, boolean fixExecuted,
                      List<String> options,
                      String recommend) {
            this.severity = severity;
            this.rootCause = rootCause;
            this.evidence = evidence;
            this.fixCommand = fixCommand;
            this.verify = verify;
            this.fixExecuted = fixExecuted;
            this.options = options;
            this.recommend = recommend;
        }
    }

    class ToolCall implements AgentEvent {
        @Getter
        private Long storedEventId;
        void setStoredEventId(Long id) { storedEventId = id; }
        @Getter
        private final String callId;
        @Getter
        private final String toolName;
        @Getter
        private final String command;
        @Getter
        private final String purpose;
        @Getter
        private final Long hostId;
        @Getter
        private final boolean readOnly;
        /**
         * true 表示这条命令**刚开始执行、护栏还没判**，readOnly 此刻不可信。
         *
         * <p>工具卡必须在命令开跑之前就出现，否则慢命令（最长 300 秒）期间界面
         * 只有转圈，用户不知道在跑哪一条。但「只读 / 写操作」这个标签要等
         * 护栏判完才知道，所以先发一条 pending=true 的占位，执行完再发真实值。
         */
        @Getter
        private final boolean pending;

        public ToolCall(String callId, String toolName, String command, String purpose,
                        Long hostId, boolean readOnly) {
            this(callId, toolName, command, purpose, hostId, readOnly, false);
        }

        public ToolCall(String callId, String toolName, String command, String purpose,
                        Long hostId, boolean readOnly, boolean pending) {
            this.callId = callId;
            this.toolName = toolName;
            this.command = command;
            this.purpose = purpose;
            this.hostId = hostId;
            this.readOnly = readOnly;
            this.pending = pending;
        }
    }

    record HostOutcome(Long hostId, String name, String status, String detail) {}

    class ToolResult implements AgentEvent {
        @Getter
        private Long storedEventId;
        void setStoredEventId(Long id) { storedEventId = id; }
        @Getter
        private final String callId;
        @Getter
        private final String toolName;
        @Getter
        private final Integer exitCode;
        @Getter
        private final boolean ok;
        @Getter
        private final long durationMs;
        @Getter
        private final String stdout;
        @Getter
        private final String stderr;
        @Getter
        private final String errorMessage;
        private boolean auditUnconfirmed;
        private boolean withoutCall;
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
        public boolean isWithoutCall() { return withoutCall; }
        ToolResult withoutCall() { withoutCall = true; return this; }
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
        public boolean isAuditUnconfirmed() { return auditUnconfirmed; }
        public ToolResult withAuditUnconfirmed(boolean value) {
            this.auditUnconfirmed = value;
            return this;
        }
        private java.util.List<HostOutcome> hostOutcomes = java.util.List.of();
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
        public java.util.List<HostOutcome> getHostOutcomes() { return hostOutcomes; }
        public ToolResult withHostOutcomes(java.util.List<HostOutcome> rows) {
            this.hostOutcomes = java.util.List.copyOf(rows);
            return this;
        }

        public ToolResult(String callId, String toolName, Integer exitCode, boolean ok,
                          long durationMs, String stdout, String stderr,
                          String errorMessage) {
            this.callId = callId;
            this.toolName = toolName;
            this.exitCode = exitCode;
            this.ok = ok;
            this.durationMs = durationMs;
            this.stdout = com.aiops.audit.AuditQueryService.redactOnly(stdout);
            this.stderr = com.aiops.audit.AuditQueryService.redactOnly(stderr);
            this.errorMessage = com.aiops.audit.AuditQueryService.redactOnly(errorMessage);
        }
    }

    class ApprovalNeeded implements AgentEvent {
        @Getter
        private final String callId;
        @Getter
        private final String toolName;
        @Getter
        private final Long hostId;
        @Getter
        private final String hostName;
        @Getter
        private final String command;
        @Getter
        private final String reason;
        @Getter
        private final String purpose;

        public ApprovalNeeded(String callId, String toolName, Long hostId, String hostName,
                              String command, String reason, String purpose) {
            this.callId = callId;
            this.toolName = toolName;
            this.hostId = hostId;
            this.hostName = hostName;
            this.command = command;
            this.reason = reason;
            this.purpose = purpose;
        }
    }

    class Review implements AgentEvent {
        @Getter
        private final String callId;
        @Getter
        private final String command;
        @Getter
        private final String risk;
        @Getter
        private final boolean allow;
        @Getter
        private final String reason;

        public Review(String callId, String command, String risk, boolean allow, String reason) {
            this.callId = callId;
            this.command = command;
            this.risk = risk;
            this.allow = allow;
            this.reason = reason;
        }
    }

    /** 用户主动停止；与执行失败分开，已执行操作不代表回滚。 */
    record Cancelled(String message) implements AgentEvent {}

    class Final implements AgentEvent {
        @Getter
        private final String text;
        @Getter
        private final int rounds;
        @Getter
        private final long totalMs;
        @Getter
        private final UsageStat usage;

        public Final(String text, int rounds, long totalMs, UsageStat usage) {
            this.text = text;
            this.rounds = rounds;
            this.totalMs = totalMs;
            this.usage = usage;
        }
    }

    /** 本轮注入了多少条记忆（用户偏好 + 相似故障案例），供界面显示提示。 */
    class MemoryUsed implements AgentEvent {
        @Getter
        private final int count;

        public MemoryUsed(int count) {
            this.count = count;
        }
    }

    record MemoryReferenced(java.util.List<java.util.Map<String, Object>> memories) implements AgentEvent {}
    record MemoryReviewStarted() implements AgentEvent {}

    class Usage implements AgentEvent {
        @Getter
        private final UsageStat usage;
        @Getter
        private final int round;

        public Usage(UsageStat usage, int round) {
            this.usage = usage;
            this.round = round;
        }
    }

    class Failed implements AgentEvent {
        @Getter
        private final String message;

        public Failed(String message) {
            this.message = message;
        }
    }

    /** 会诊计划：派了哪些智能体、依据是什么。 */
    class PanelPlan implements AgentEvent {
        @Getter
        private final List<String> roles;
        @Getter
        private final String reason;

        public PanelPlan(List<String> roles, String reason) {
            this.roles = roles;
            this.reason = reason;
        }
    }

    /** 单个智能体的结论；ok=false 表示该方向未完成。 */
    class ExpertOpinion implements AgentEvent {
        private final String roleKey;
        @Getter
        private final String role;
        @Getter
        private final String color;
        @Getter
        private final String text;
        @Getter
        private final boolean ok;

        public ExpertOpinion(String role, String color, String text, boolean ok) {
            this(null, role, color, text, ok);
        }

        public ExpertOpinion(String roleKey, String role, String color,
                             String text, boolean ok) {
            this.roleKey = roleKey;
            this.role = role;
            this.color = color;
            this.text = text;
            this.ok = ok;
        }

        /** 名片 key，前端据此渲染该专家的领域图标。 */
        public String getRoleKey() {
            return roleKey;
        }
    }

    /** 某位专家开始分析：前端据此显示「正在分析…」，不必等结论才看得到进度。 */
    class ExpertStarted implements AgentEvent {
        @Getter
        private final String roleKey;
        @Getter
        private final String role;
        @Getter
        private final String color;

        public ExpertStarted(String roleKey, String role, String color) {
            this.roleKey = roleKey;
            this.role = role;
            this.color = color;
        }
    }

    /**
     * 本次真正执行任务的专家（被点名的部署智能体）。
     *
     * <p>前端据此把执行人头像从通用的「AI」换成这位专家的图案与配色。
     */
    class Executor implements AgentEvent {
        @Getter
        private final String key;
        @Getter
        private final String name;
        @Getter
        private final String color;

        public Executor(String key, String name, String color) {
            this.key = key;
            this.name = name;
            this.color = color;
        }
    }

    /** 子代理的启动 / 结束状态：前端据此画「协作排查」卡片。 */
    @Getter
    class Subagent implements AgentEvent {            private final String id;
        @Getter
        private final String role;
        @Getter
        private final String task;
        /** STARTED / FINISHED / FAILED */
        @Getter
        private final String status;
        @Getter
        private final String summary;
        @Getter
        private final String error;
        @Getter
        private final long durationMs;

        public Subagent(String id, String role, String task, String status,
                        String summary, String error, long durationMs) {
            this.id = id;
            this.role = role;
            this.task = task;
            this.status = status;
            this.summary = summary;
            this.error = error;
            this.durationMs = durationMs;
        }
    }

    /**
     * 子代理内部的一步（命令、输出、思考片段）。
     *
     * <p>子代理的工具调用不直接复用 ToolCall/ToolResult，
     * 否则会混进主对话的工具卡片里；带上 subagentId 后，
     * 前端可以只在「子代理详情」里展示这些步骤。
     */
    class SubagentStep implements AgentEvent {
        @Getter
        private final String subagentId;
        /** tool_call / tool_result / text / reasoning / approval */
        @Getter
        private final String kind;
        @Getter
        private final String command;
        @Getter
        private final String purpose;
        @Getter
        private final String text;
        @Getter
        private final Boolean ok;
        @Getter
        private final Integer exitCode;
        @Getter
        private final long durationMs;
        @Getter
        private final Long hostId;

        public SubagentStep(String subagentId, String kind, String command, String purpose,
                            String text, Boolean ok, Integer exitCode, long durationMs,
                            Long hostId) {
            this.subagentId = subagentId;
            this.kind = kind;
            this.command = command;
            this.purpose = purpose;
            this.text = text;
            this.ok = ok;
            this.exitCode = exitCode;
            this.durationMs = durationMs;
            this.hostId = hostId;
        }
    }
}
