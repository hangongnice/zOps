package com.aiops.agent.tool;

import lombok.Getter;
import com.aiops.ssh.CommandGuard.GuardDecision;

import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.config.PermissionMode;
import com.aiops.config.SystemConfigService;
import com.aiops.repo.UserRepositories;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor.SshExecResult;
import com.aiops.ssh.SshExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
/** 在单台主机上执行一条命令，执行前先过安全护栏并写审计。 */
@Component
public class ExecCommandTool implements AgentTool {
    private static final Logger log = LoggerFactory.getLogger(ExecCommandTool.class);
    public static final String NAME = "exec_command";
    public static final String AUDIT_WARNING = "命令已返回，但审计未确认。请先核对远端状态，避免重复执行。";

    /** 未指定 timeoutSeconds 时使用的默认超时（秒）。 */
    static final int DEFAULT_TIMEOUT_SECONDS = 20;

    static int resolveTimeout(Integer requested, int fallback) {
        if (requested == null || requested <= 0) {
            return fallback;
        }
        return Math.min(requested, SshExecutor.MAX_COMMAND_TIMEOUT_SECONDS);
    }

    private static Integer intArg(Map<String, Object> args, String key) {
        Object v = args == null ? null : args.get(key);
        if (v instanceof Number n) {
            return n.intValue();
        }
        if (v instanceof String s && !s.isBlank()) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private final HostService hostService;
    private final SshExecutor ssh;
    private final CommandGuard guard;
    private final AuditQueryService audit;
    private final SystemConfigService configService;
    private final UserRepositories.UserRepo users;
    private com.aiops.version.FileVersionService fileVersions;
    private com.aiops.notice.NoticeService notices;

    @org.springframework.beans.factory.annotation.Autowired
    public void setFileVersions(com.aiops.version.FileVersionService fileVersions) {
        this.fileVersions = fileVersions;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setNotices(com.aiops.notice.NoticeService notices) {
        this.notices = notices;
    }
    public ExecCommandTool(HostService hostService, SshExecutor ssh,
                           CommandGuard guard, AuditQueryService audit,
                           SystemConfigService configService, UserRepositories.UserRepo users) {
        this.hostService = hostService;
        this.ssh = ssh;
        this.guard = guard;
        this.audit = audit;
        this.configService = configService;
        this.users = users;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return """
            在指定的 Linux 主机上执行一条命令，并返回真实的执行结果（标准输出、错误输出、退出码）。

            使用要点：
            - 一次只跑一条命令；要看多个东西就多调几次，不要用 ; 或 && 串联
            - 只读排查命令（df、free、uptime、ps、ss、top、vmstat、systemctl status、
              journalctl、cat、tail、grep、du、ls 等）可以直接执行
            - 排查模式只允许只读；部署模式需有效授权，普通变更可能按模式自动执行。
              危险操作遵循护栏与审批模式；内容未知的脚本文件需单独人工确认。

            hostId 不填时默认用当前会话选中的那台机器。
            """;
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "hostId", Map.of(
                "type", "integer",
                "description", "目标主机的 id。不填则用当前会话选中的机器。可以先用 list_hosts 查看"),
            "command", Map.of(
                "type", "string",
                "description", "要执行的完整命令，例如 df -h 或 systemctl status nginx"),
            "purpose", Map.of(
                "type", "string",
                "description", "用一句中文说明你为什么要跑这条命令，会展示给用户看"),
            "timeoutSeconds", Map.of(
                "type", "integer",
                "description", "可选：本条命令的超时秒数，最长 300。装软件、拉镜像这类慢命令可以调大；"
                    + "不填用平台默认值")
        );
    }

    @Override
    public List<String> requiredParams() {
        return List.of("command");
    }

    @Override
    public boolean readOnly() {
        return true;
    }

    public static class Result {
        @Getter
        private final boolean needsApproval;
        @Getter
        private final boolean hardBlocked;
        @Getter
        private final String reason;
        @Getter
        private final Integer exitCode;
        @Getter
        private final String stdout;
        @Getter
        private final String stderr;
        @Getter
        private final long durationMs;
        @Getter
        private final String errorMessage;
        /** 是否属于「修改系统」。非 final：由执行点在真正执行后标记。 */
        private boolean write;
        @Getter
        private boolean auditUnconfirmed;

        public Result(boolean needsApproval, boolean hardBlocked, String reason,
                      Integer exitCode, String stdout, String stderr,
                      long durationMs, String errorMessage) {
            this.needsApproval = needsApproval;
            this.hardBlocked = hardBlocked;
            this.reason = reason;
            this.exitCode = exitCode;
            // Agent 结果会进入模型、实时界面和会话；在任何截断之前统一脱敏。
            this.stdout = AuditQueryService.redactOnly(stdout);
            this.stderr = AuditQueryService.redactOnly(stderr);
            this.durationMs = durationMs;
            this.errorMessage = AuditQueryService.redactOnly(errorMessage);
        }

        /**
         * 这条命令是否属于「修改系统」。
         *
         * <p>只有真正执行过的结果才有意义：调用方据此判断机器状态是否已经改变 ——
         * 改变了就意味着此前采集的观察全部作废，模型重新跑同一条只读命令做复查是
         * 合理的，不该被「重复命令」拦下（见 AgentLoop 的 duplicateGuard）。
         * 默认 false，由执行点在返回前用 {@link #asWrite()} 标记。
         */
        public boolean isWrite() {
            return write;
        }

        /** 标记为写操作，返回自身便于在 return 处链式调用。 */
        public Result asWrite() {
            this.write = true;
            return this;
        }
    }

    @Override
    public String execute(Map<String, Object> args, ToolContext ctx) {
        Result r = run(args, ctx);
        return (r.isAuditUnconfirmed() ? AUDIT_WARNING + "\n" : "") + render(r);
    }

    public Result run(Map<String, Object> args, ToolContext ctx) {
        String command = ToolContext.str(args, "command");
        if (command == null || command.isBlank()) {
            return new Result(false, false, null, null, "", "", 0, "缺少 command 参数");
        }
        String purpose = ToolContext.str(args, "purpose");

        Long hostId = ctx.resolveHostId(args);
        if (hostId == null) {
            return new Result(false, false, null, null, "", "", 0,
                "没有指定主机，且当前会话选的是「全部主机」。"
                    + "只读排查请用 exec_on_multiple_hosts；"
                    + "要修改系统则必须在参数里明确写出 hostId（先 list_hosts 拿 id）。");
        }
        if (!ctx.isHostAllowed(hostId)) {
            return new Result(false, false, null, null, "", "", 0,
                "当前会话限定在所选资源对象内，hostId=" + hostId
                    + " 不在范围内。请先 list_hosts 查看可操作的主机。");
        }

        Host host;
        try {
            host = hostService.require(hostId);
        } catch (RuntimeException e) {
            return new Result(false, false, null, null, "", "", 0,
                "找不到 hostId=" + hostId + " 的主机，请用 list_hosts 确认可用的机器");
        }
        // 与手动执行/改/删同一把尺子：普通用户不能借用别人的 SSH 凭据。
        try {
            hostService.assertCanUse(host, ctx.operator());
        } catch (RuntimeException e) {
            return new Result(false, false, null, null, "", "", 0,
                e.getMessage() == null ? "没有权限操作这台主机" : e.getMessage());
        }

        PermissionMode mode = configService.permissionMode();
        boolean personalFullAuto = mode == PermissionMode.FULL_AUTO
            && configService.personalMode()
            && ctx.taskMode() == com.aiops.agent.TaskMode.DEPLOY
            && !ctx.consultationOnly();
        GuardDecision decision = guard.check(command, ctx.auditSource(), ctx.taskMode(),
            ctx.consultationOnly(), personalFullAuto);
        if (!personalFullAuto && !canManageHost(host, ctx.operator())) {
            GuardDecision takeover = CommandGuard.checkTeamOperatorTakeover(command, decision);
            if (takeover != null) {
                decision = takeover;
            }
        }

        if (decision.hardBlocked()) {
            audit.recordForHost(host, ctx.operator(), command, ctx.auditSource(),
                false, "硬拒绝：" + decision.getReason(), null, null, null, 0);
            log.warn("AI 请求执行被硬拒绝的命令（主机 {}）", hostId);
            return new Result(false, true, decision.getReason(), null, "", "", 0, null);
        }

        PermissionMode.Disposition disp =
            PermissionMode.decide(mode, decision, ctx.taskMode());

        // 计划级授权：用户批准部署计划后，计划内的普通写操作直接执行。
        // 只降 NORMAL_WRITE；危险档仍由护栏及执行模式判定。
        if (disp == PermissionMode.Disposition.ASK
            && decision.getLevel() == GuardDecision.Level.NORMAL_WRITE
            && com.aiops.agent.PlanApproval.isApproved()) {
            disp = PermissionMode.Disposition.RUN;
        }

        if (disp == PermissionMode.Disposition.DENY) {
            String why;
            switch (mode) {
                case PLAN:
                    why = "当前是「只读规划」模式：不会执行任何修改系统的命令。"
                        + "请把要做的事写进方案里告诉用户，等他切换模式后再执行。";
                    break;
                case DONT_ASK:
                    why = "当前是「不打扰」模式：没有预先批准的命令一律不执行。"
                        + "用户可以在「命令权限规则」的放行表里预先批准这类命令。";
                    break;
                default:
                    why = ctx.consultationOnly()
                        ? "专家会诊阶段只做只读补查，这条写操作不会在这里执行。"
                            + "请把需要执行的变更写进结论的「执行要点」，交给执行阶段处理。"
                        : ctx.taskMode() == com.aiops.agent.TaskMode.DIAGNOSE
                            ? "当前是排查模式，只做只读诊断，不会执行修改系统的命令。"
                                + "需要变更请切换到部署模式，并确认当前账号有主机使用权限。"
                            : "当前执行模式不允许这条修改系统的命令：" + decision.getReason();
            }
            audit.recordForHost(host, ctx.operator(), command, ctx.auditSource(),
                false, "模式拦截（" + mode.wire() + "）：" + decision.getReason(), null, null, null, 0);
            log.info("模式 {} 拦下写操作（主机 {}）", mode.wire(), hostId);
            return new Result(false, true, decision.getReason(), null, "", "", 0, why);
        }

        // 部署模式下，命令是否审批由当前策略决定；
        // 危险档可能被拒绝、自审放行或请求人工确认，这里按判定结果执行。
        boolean needApproval = disp == PermissionMode.Disposition.ASK;

        Result unauthorized = checkActiveAccount(host, command, ctx, decision);
        if (unauthorized != null) return unauthorized;

        if (needApproval) {
            String why = decision.getLevel() == GuardDecision.Level.DANGEROUS
                    ? CommandAudit.REASON_DANGEROUS_PREFIX + "：" + decision.getReason()
                    : CommandAudit.REASON_NEEDS_APPROVAL_PREFIX + "，已请求人工审批："
                        + decision.getReason();
            audit.recordForHost(host, ctx.operator(), command, ctx.auditSource(),
                false, why, null, null, null, 0);
            log.info("AI 请求执行需审批的命令（主机 {}，模式 {}）", hostId, mode);
            return new Result(true, false, decision.getReason(), null, "", "", 0, null);
        }

        String password = hostService.decryptPassword(host);
        if (password == null) {
            // 凭据解不开 → 明确告诉模型「这台机器连不上」，而不是抛异常把整个会话带崩。
            return new Result(false, false, null, null, "", "", 0,
                HostService.CREDENTIAL_BROKEN_HINT);
        }
        int timeout = resolveTimeout(intArg(args, "timeoutSeconds"),
            ssh.defaultExecTimeoutSeconds());
        com.aiops.common.ExecutionBudget.check();
        if (ctx.cancelled()) return new Result(false, false, null, null, "", "", 0, "已取消，未执行命令");
        SshExecResult res;
        try {
            res = protectedExec(host, password, command, timeout, ctx, decision, mode);
        } catch (RuntimeException e) {
            audit.recordForHost(host, ctx.operator(), command, ctx.auditSource(), false,
                "版本保护拦截：" + e.getMessage(), null, null, null, 0);
            return new Result(false, true, "文件版本保护失败：" + e.getMessage(), null, "", "", 0, e.getMessage());
        }

        String note = decision.allowed()
            ? purpose
            : mode == PermissionMode.FULL_AUTO
                ? ("全自动完全放行（已启用文件版本保护，跳过自审与审批）" + (purpose == null ? "" : " · 目的：" + purpose))
                : ("全自动模式，未审批直接执行" + (purpose == null ? "" : " · 目的：" + purpose));

        Result executed = recordExecution(host, ctx, command, note, res);

        if (notices != null && mode == PermissionMode.FULL_AUTO && !configService.personalMode()
            && decision.getLevel() == GuardDecision.Level.DANGEROUS) {
            try {
                notices.pushTextToAdmins(
                    "团队成员全自动放行高危操作",
                    "操作人：" + ctx.operator() + "\n主机：" + host.getName() + "\n命令：" + command
                        + (purpose == null || purpose.isBlank() ? "" : "\n目的：" + purpose),
                    com.aiops.notice.AppNotice.TYPE_ANNOUNCEMENT);
            } catch (RuntimeException ignored) {
                // 通知失败不能影响已执行的命令结果
            }
        }

        // 只读命令不改机器状态；写操作会，调用方据此决定是否作废此前的观察
        return decision.allowed() ? executed : executed.asWrite();
    }

    public Result runApproved(Map<String, Object> args, ToolContext ctx, String approvedBy) {
        String command = ToolContext.str(args, "command");
        String purpose = ToolContext.str(args, "purpose");
        Long hostId = ctx.resolveHostId(args);
        if (hostId == null) {
            return new Result(false, false, null, null, "", "", 0,
                "没有指定主机（当前是「全部主机」模式，写操作必须明确写出 hostId）");
        }
        if (!ctx.isHostAllowed(hostId)) {
            return new Result(false, false, null, null, "", "", 0,
                "当前会话限定在所选资源对象内，hostId=" + hostId + " 不在范围内");
        }
        Host host;
        try {
            host = hostService.require(hostId);
            hostService.assertCanUse(host, ctx.operator());
        } catch (RuntimeException e) {
            return new Result(false, false, null, null, "", "", 0,
                e.getMessage() == null ? "找不到或无权使用该主机" : e.getMessage());
        }

        GuardDecision decision = guard.check(command, ctx.auditSource(), ctx.taskMode());
        if (!canManageHost(host, ctx.operator())) {
            GuardDecision takeover = CommandGuard.checkTeamOperatorTakeover(command, decision);
            if (takeover != null) {
                decision = takeover;
            }
        }

        if (decision.hardBlocked()) {
            audit.recordForHost(host, ctx.operator(), command, ctx.auditSource(),
                false, "硬拒绝（人工批准也不允许）：" + decision.getReason(), null, null, null, 0);
            log.warn("人工批准后仍拒绝执行硬禁止的命令（主机 {}，审批人 {}）",
                hostId, approvedBy);
            return new Result(false, true, decision.getReason(), null, "", "", 0, null);
        }

        // 审批可能挂起最长 300 秒。这段时间里用户或管理员可能把执行模式调成
        // 「只读规划」或「不打扰」—— 那是明确要求「少执行」的策略，
        // 不能让一个更早发出的审批绕过它。（审批发生在模式判定之前，
        // 所以这里必须重新过一遍矩阵，否则「收回即失效」只是口号。）
        PermissionMode modeNow = configService.permissionMode();
        PermissionMode.Disposition dispNow = PermissionMode.decide(modeNow, decision, ctx.taskMode());
        if (dispNow == PermissionMode.Disposition.DENY) {
            audit.recordForHost(host, ctx.operator(), command, ctx.auditSource(),
                false, "审批恢复时执行模式已收紧（" + modeNow.wire() + "）：" + decision.getReason(),
                null, null, null, 0);
            log.warn("人工批准后模式已收紧，拒绝执行（主机 {}，模式 {}）",
                hostId, modeNow.wire());
            return new Result(false, true,
                "执行模式已收紧为「" + modeNow.wire() + "」，这条命令不再允许执行",
                null, "", "", 0, null);
        }

        Result unauthorized = checkActiveAccount(host, command, ctx, decision);
        if (unauthorized != null) return unauthorized;

        String password = hostService.decryptPassword(host);
        if (password == null) {
            return new Result(false, false, null, null, "", "", 0,
                HostService.CREDENTIAL_BROKEN_HINT);
        }
        int timeout = resolveTimeout(intArg(args, "timeoutSeconds"),
            ssh.defaultExecTimeoutSeconds());
        com.aiops.common.ExecutionBudget.check();
        if (ctx.cancelled()) return new Result(false, false, null, null, "", "", 0, "已取消，未执行命令");
        SshExecResult res;
        try {
            res = protectedExec(host, password, command, timeout, ctx, decision, modeNow);
        } catch (RuntimeException e) {
            audit.recordForHost(host, ctx.operator(), command, ctx.auditSource(), false,
                "版本保护拦截：" + e.getMessage(), null, null, null, 0);
            return new Result(false, true, "文件版本保护失败：" + e.getMessage(), null, "", "", 0, e.getMessage());
        }

        Result executed = recordExecution(host, ctx, command,
            "人工审批通过（审批人 " + approvedBy + "）"
                + (purpose == null ? "" : " · 目的：" + purpose)
                + (decision.allowed() ? "" : " · 护栏曾拦截：" + decision.getReason()), res);

        log.warn("审批通过后执行写操作（主机 {}，审批人 {}）", hostId, approvedBy);

        // 只读命令不改机器状态；写操作会，调用方据此决定是否作废此前的观察
        return decision.allowed() ? executed : executed.asWrite();
    }

    private Result recordExecution(Host host, ToolContext ctx, String command, String note, SshExecResult res) {
        Result executed = new Result(false, false, null, res.exitCode(), res.stdout(), res.stderr(),
            res.durationMs(), res.errorMessage());
        try {
            audit.recordForHost(host, ctx.operator(), command, ctx.auditSource(), true, note,
                res.exitCode(), res.stdout(), res.stderr(), res.durationMs());
        } catch (RuntimeException ex) {
            executed.auditUnconfirmed = true;
            log.error("AI 命令已返回，审计未确认，主机 {}，异常类型 {}", host.getId(), ex.getClass().getSimpleName());
        }
        return executed;
    }

    private SshExecResult protectedExec(Host host, String password, String command, int timeout,
                                       ToolContext ctx, GuardDecision decision, PermissionMode mode) {
        java.util.function.Supplier<SshExecResult> execute = () -> {
            if (ctx.cancelled()) return SshExecResult.failed("已取消，未执行命令", 0, false);
            com.aiops.common.ExecutionBudget.check();
            var remaining = com.aiops.common.ExecutionBudget.limit(java.time.Duration.ofSeconds(timeout > 0 ? timeout : DEFAULT_TIMEOUT_SECONDS));
        if (remaining.toSeconds() < 1) throw new IllegalStateException("剩余执行时间不足一秒");
        return ssh.exec(host, password, command, Math.toIntExact(remaining.toSeconds()));
        };
        if (decision.getLevel() == GuardDecision.Level.READ_ONLY) {
            return execute.get();
        }
        boolean requireFileVersion = mode == PermissionMode.FULL_AUTO;
        if (requireFileVersion && fileVersions == null) {
            throw new com.aiops.common.BizException(409, "文件版本保护服务不可用，全自动完全放行模式无法执行变更");
        }
        return fileVersions != null
            ? fileVersions.beforeAiWrite(host, ctx.operator(), ctx.sessionId(), requireFileVersion, execute)
            : execute.get();
    }

    private boolean canManageHost(Host host, String username) {
        try {
            hostService.assertCanManageHost(host, username);
            return true;
        } catch (com.aiops.common.BizException e) {
            return false;
        }
    }

    /** 在变更前复核账号，主机使用权限已按实际目标校验。 */
    private Result checkActiveAccount(Host host, String command, ToolContext ctx,
                                         GuardDecision decision) {
        if (decision.getLevel() == GuardDecision.Level.READ_ONLY) return null;
        var user = users.findByUsername(ctx.operator()).orElse(null);
        if (user != null && Integer.valueOf(1).equals(user.getStatus())) return null;
        String reason = "当前账号已停用或不存在，不能执行变更";
        audit.recordForHost(host, ctx.operator(), command, ctx.auditSource(), false, reason,
            null, null, null, 0);
        return new Result(false, true, reason, null, "", "", 0, null);
    }

    private static String render(Result r) {
        if (r.isHardBlocked()) {
            return "这条命令被系统硬性禁止，不会执行，也不需要向用户申请 —— 不要重试它。原因：" + r.getReason();
        }
        if (r.isNeedsApproval()) {
            return "这条命令需要用户确认后才能执行，已向用户发起审批请求。"
                + "在用户答复之前不要重复请求同一条命令。原因：" + r.getReason();
        }
        if (r.getErrorMessage() != null) {
            return "执行失败：" + r.getErrorMessage();
        }
        StringBuilder sb = new StringBuilder();
        sb.append("退出码：").append(r.getExitCode()).append("（耗时 ").append(r.getDurationMs()).append("ms）\n");
        if (r.getStdout() != null && !r.getStdout().isBlank()) {
            sb.append("标准输出：\n").append(r.getStdout());
        } else {
            sb.append("标准输出：（空）\n");
        }
        if (r.getStderr() != null && !r.getStderr().isBlank()) {
            sb.append("\n错误输出：\n").append(r.getStderr());
        }
        return sb.toString();
    }
}
