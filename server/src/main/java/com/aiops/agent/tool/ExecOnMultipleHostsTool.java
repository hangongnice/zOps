package com.aiops.agent.tool;

import lombok.Getter;
import com.aiops.ssh.CommandGuard.GuardDecision;

import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.agent.AgentEvent.HostOutcome;
import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.batch.BatchEngine;
import com.aiops.batch.BatchHostResult;
import com.aiops.repo.TaskRepositories;
import com.aiops.batch.BatchTask;
import com.aiops.config.PermissionMode;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.CommandGuard;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
/** 在多台（或全部）主机上并行执行同一条命令。 */
@Component
public class ExecOnMultipleHostsTool implements AgentTool {
    public static final String NAME = "exec_on_multiple_hosts";
    private final HostService hostService;
    private final BatchEngine batchEngine;
    private final TaskRepositories.BatchHostResultRepo resultRepo;
    private final CommandGuard guard;
    private final AuditQueryService audit;
    private final SystemConfigService configService;
    public ExecOnMultipleHostsTool(HostService hostService, BatchEngine batchEngine,
                                   TaskRepositories.BatchHostResultRepo resultRepo, CommandGuard guard,
                                   AuditQueryService audit, SystemConfigService configService) {
        this.hostService = hostService;
        this.batchEngine = batchEngine;
        this.resultRepo = resultRepo;
        this.guard = guard;
        this.audit = audit;
        this.configService = configService;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return """
            在多台（或全部）主机上执行同一条命令，并行执行并各自返回结果。

            什么时候该用它：
            - 用户说"所有机器""每台机器""全部主机""这几台"
            - 需要横向对比多台机器的同一项指标（比如"看看哪台磁盘快满了"）
            - 用户要看的同一项信息在多台机器上各查一遍（比如"看看每台的负载"）

            什么时候不该用它：
            - 只针对一台机器 → 用 exec_command
            - 要修改系统（重启服务、改配置）→ exec_command 在指定的那一台上执行；
              一条命令同时改多台机器的风险不可预估，这条通道不做
            - 命令需要逐台不同的参数 → 分别调 exec_command
            - 每台机器的情况不同、要分别判断该做什么 → 用 exec_command 逐台处理

            只读命令直接执行。**这条通道只做只读排查**：修改系统的命令一律不会在
            多台机器上下发 —— 要修改，先用 list_hosts 确认目标，再用 exec_command
            在那一台上执行。被硬性禁止的命令（命令替换、碰 K8S 核心组件）不会执行，
            也别反复试探。

            hostIds 不填表示【全部主机】。
            返回值里每台机器的输出是分开的，请逐台分析，不要笼统概括。
            """;
    }

    @Override
    public Map<String, Object> parameters() {
        Map<String, Object> hostIds = new LinkedHashMap<>();
        hostIds.put("type", "array");
        hostIds.put("items", Map.of("type", "integer"));
        hostIds.put("description", "目标主机的 id 列表。不填或用空数组表示全部主机。"
            + "先用 list_hosts 查看有哪些机器");

        return Map.of(
            "hostIds", hostIds,
            "command", Map.of(
                "type", "string",
                "description", "要在所有目标主机上执行的命令，例如 df -h"),
            "purpose", Map.of(
                "type", "string",
                "description", "用一句中文说明为什么要在多台机器上跑这条命令")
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
        private final boolean hardBlocked;
        @Getter
        private final String reason;
        @Getter
        private final String rendered;
        private final List<HostOutcome> hosts;

        public Result(boolean hardBlocked, String reason, String rendered) {
            this(hardBlocked, reason, rendered, List.of());
        }
        public Result(boolean hardBlocked, String reason, String rendered, List<HostOutcome> hosts) {
            this.hardBlocked = hardBlocked;
            this.reason = reason;
            this.rendered = AuditQueryService.redactOnly(rendered);
            this.hosts = List.copyOf(hosts);
        }
        public List<HostOutcome> hosts() { return hosts; }
        public boolean fullySuccessful() { return !hardBlocked && hosts.stream().allMatch(h -> "ok".equals(h.status())); }
    }

    public static class Pre {
        @Getter
        private final GuardDecision decision;
        @Getter
        private final boolean needsApproval;
        @Getter
        private final List<Long> hostIds;
        @Getter
        private final String scopeLabel;

        public Pre(GuardDecision decision, boolean needsApproval,
                   List<Long> hostIds, String scopeLabel) {
            this.decision = decision;
            this.needsApproval = needsApproval;
            this.hostIds = hostIds;
            this.scopeLabel = scopeLabel;
        }

        public boolean hardBlocked() {
            return decision.hardBlocked();
        }

        public boolean isWrite() {
            return decision.getLevel() != GuardDecision.Level.READ_ONLY;
        }

        public String reason() {
            return decision.getReason();
        }
    }

    // 本工具只执行只读命令，与单机 exec_command 按模式判断的行为有意不同：
    // 一条命令修改 N 台机器的风险不可预估，提示用户「要改系统请先选定具体某一台」。
    // 该差异由 PermissionMatrixParityTest#divergence_isIntentional_forWrites 固定，不要统一。
    public Pre preCheck(Map<String, Object> args, ToolContext ctx) {
        String command = ToolContext.str(args, "command");
        if (command == null || command.isBlank()) {
            return new Pre(GuardDecision.hardBlock("缺少 command 参数"), false,
                List.of(), "");
        }

        List<Long> hostIds = parseHostIds(args);
        if (hostIds.isEmpty()) {
            // 默认范围也按归属收窄：普通用户不能因为"不填 hostIds"就打到全平台。
            List<Host> all = hostService.listVisible(ctx.operator());
            hostIds = new ArrayList<>();
            for (int i = 0; i < all.size(); i++) {
                hostIds.add(all.get(i).getId());
            }
        } else {
            // 显式指定的主机逐个校验归属；无权的主机直接剔除，绝不借用别人的凭据。
            List<Long> allowed = new ArrayList<>();
            for (Long id : hostIds) {
                try {
                    Host h = hostService.require(id);
                    hostService.assertCanUse(h, ctx.operator());
                    allowed.add(id);
                } catch (RuntimeException ignored) {
                    // 不存在或不属于当前用户
                }
            }
            hostIds = allowed;
        }

        // 业务对象模式：无论 AI 填了什么，都只能落在对象内的主机上
        hostIds.removeIf(id -> !ctx.isHostAllowed(id));

        if (hostIds.isEmpty()) {
            return new Pre(GuardDecision.hardBlock(ctx.hostScope() != null
                ? "当前资源对象里没有可操作的主机"
                : "系统里还没有你可操作的主机"), false, List.of(), "");
        }

        String scope = scopeLabel(hostIds);
        String auditScope = "[批量] " + command + "（" + hostIds.size() + " 台："
            + hostNames(hostIds) + "）";
        GuardDecision d = guard.check(command, ctx.auditSource(), ctx.taskMode());

        if (d.hardBlocked()) {
            audit.record(null, ctx.operator(), auditScope,
                ctx.auditSource(), false, "硬拒绝：" + d.getReason(), null, null, null, 0);
            return new Pre(d, false, hostIds, scope);
        }

        PermissionMode mode = configService.permissionMode();
        PermissionMode.Disposition disp =
            PermissionMode.decide(mode, d, ctx.taskMode());

        if (disp == PermissionMode.Disposition.DENY) {
            audit.record(null, ctx.operator(), auditScope, ctx.auditSource(),
                false, "模式拦截（" + mode.wire() + "）：" + d.getReason(), null, null, null, 0);
            return new Pre(GuardDecision.hardBlock(
                mode == PermissionMode.PLAN
                    ? "当前是「只读规划」模式：批量修改系统不会被下发。请把方案讲给用户。"
                    : "当前是「不打扰」模式：批量写操作只在预先批准过时才执行。"),
                false, hostIds, scope);
        }

        if (disp != PermissionMode.Disposition.DENY
            && d.getLevel() != GuardDecision.Level.READ_ONLY) {
            audit.record(null, ctx.operator(), auditScope, ctx.auditSource(),
                false, "批量范围禁写：" + d.getReason(), null, null, null, 0);
            return new Pre(GuardDecision.hardBlock(
                "当前目标是全部主机（批量范围），只能做只读排查。"
                    + "要修改系统，请让用户先选定具体某一台主机再执行。"),
                false, hostIds, scope);
        }

        // 走到这里的一定是「只读 + 当前模式放行」：上面的分支已经把
        // 硬拒绝 / 模式拦截 / 批量范围禁写 全部拦下（批量只允许只读，
        // 由 PermissionMatrixParityTest#divergence_isIntentional_forWrites 钉住），
        // 因此这里没有「需审批」的中间态。
        return new Pre(d, false, hostIds, scope);
    }

    public Result executeAuthorized(Map<String, Object> args, ToolContext ctx, Pre pre, String approvedBy) {
        String command = ToolContext.str(args, "command");
        String purpose = ToolContext.str(args, "purpose");

        if (pre.hardBlocked()) {
            return new Result(true, pre.reason(),
                "这条命令被硬性禁止，没有在任何主机上执行：" + pre.reason());
        }

        // 防御性兜底：与 preCheck 互为兜底，两处都留审计。
        // preCheck 已经保证非只读到不了这里（批量只允许只读），
        // approvedBy 实际不会有值 —— 参数保留是为了与单机执行工具的调用形状一致。
        if (pre.isWrite()) {
            return new Result(true, "批量范围禁止写操作",
                "这条修改系统的命令没有在任何主机上执行：批量范围只能做只读排查，"
                    + "要改系统请先选定具体某一台主机。");
        }

        boolean writeAuthorized = pre.isWrite();

        String question = purpose == null || purpose.isBlank()
            ? "AI 批量执行：" + command
            : purpose;

        BatchTask task = batchEngine.createTask(pre.getHostIds(), question, command,
            BatchTask.MODE_AI, ctx.operator(), writeAuthorized);

        batchEngine.run(task.getId(), pre.getHostIds(), writeAuthorized);

        List<BatchHostResult> results = resultRepo.findByBatchIdOrderByIdAsc(task.getId());
        Map<Long, BatchHostResult> indexed = new LinkedHashMap<>();
        for (BatchHostResult row : results) indexed.put(row.getHostId(), row);
        List<HostOutcome> outcomes = pre.getHostIds().stream().map(id -> {
            var row = indexed.get(id);
            if (row == null) return new HostOutcome(id, "#" + id, "unknown", "未收到执行结果");
            boolean ok = Integer.valueOf(1).equals(row.getOk());
            String detail = ok ? row.getStdout() : (row.getErrorMessage() == null || row.getErrorMessage().isBlank() ? row.getStderr() : row.getErrorMessage());
            String state = switch (row.getRunState()) {
                case "SUCCESS" -> "ok";
                case "UNKNOWN", "RUNNING" -> "unknown";
                case "NOT_RUN" -> "skipped";
                default -> "failed";
            };
            return new HostOutcome(id, AuditQueryService.sanitize(row.getHostName()), state,
                truncate(AuditQueryService.redactOnly(detail == null ? "" : detail).strip(), 180));
        }).toList();
        return new Result(false, null, render(command, results, pre.isWrite()), outcomes);
    }

    @Override
    public String execute(Map<String, Object> args, ToolContext ctx) {
        Pre pre = preCheck(args, ctx);
        if (pre.hardBlocked()) {
            return "这条命令被硬性禁止，没有在任何主机上执行：" + pre.reason();
        }
        if (pre.isNeedsApproval()) {
            return "这条命令需要用户授权后才能批量执行，当前没有执行。原因：" + pre.reason();
        }
        return executeAuthorized(args, ctx, pre, null).getRendered();
    }

    private String scopeLabel(List<Long> hostIds) {
        return "全部主机（" + hostIds.size() + " 台）";
    }

    private String hostNames(List<Long> hostIds) {
        // 一次批量取回，避免为拼审计摘要再对每台主机逐条查库。
        Map<Long, String> names = hostService.namesByIds(hostIds);
        StringBuilder joined = new StringBuilder();
        for (Long id : hostIds) {
            if (joined.length() > 0) {
                joined.append('、');
            }
            joined.append(names.getOrDefault(id, "id=" + id));
        }
        return joined.toString();
    }

    private String render(String command, List<BatchHostResult> results, boolean isWrite) {
        if (results.isEmpty()) {
            return "批量执行没有产生结果（可能是目标主机都不存在）";
        }
        long okCount = 0;
        for (int i = 0; i < results.size(); i++) {
            if (results.get(i).getOk() == 1) {
                okCount++;
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("在 ").append(results.size()).append(" 台主机上执行「")
          .append(command).append("」，成功 ").append(okCount).append(" 台：\n\n");

        for (BatchHostResult r : results) {
            sb.append("=== ").append(r.getHostName())
              .append("（").append(r.getHostAddr()).append("） ===\n");
            if (r.getOk() != 1) {
                sb.append(switch (r.getRunState()) {
                    case "UNKNOWN", "RUNNING" -> "状态：结果未知";
                    case "NOT_RUN" -> "状态：未执行";
                    default -> "状态：执行失败";
                });
                if (r.getExitCode() != null) {
                    sb.append("（退出码 ").append(r.getExitCode()).append("）");
                }
                sb.append('\n');
                if (r.getErrorMessage() != null && !r.getErrorMessage().isBlank()) {
                    sb.append("原因：").append(r.getErrorMessage()).append('\n');
                }
            } else {
                sb.append("状态：成功\n");
            }
            String out = r.getStdout();
            if (out != null && !out.isBlank()) {
                sb.append("输出：\n").append(truncate(out, 1500)).append('\n');
            }
            if (r.getStderr() != null && !r.getStderr().isBlank()) {
                sb.append("错误输出：\n").append(truncate(r.getStderr(), 500)).append('\n');
            }
            sb.append('\n');
        }

        if (isWrite) {
            sb.append("这是一条修改系统的命令，请逐台核对结果：哪几台生效、哪几台失败，")
              .append("失败的说明原因。必要时建议用一条只读命令复查（例如再查一次状态）。");
        } else {
            sb.append("请逐台分析上面的结果，指出需要关注的主机并说明依据（引用具体数字）。");
        }
        return sb.toString();
    }

    private List<Long> parseHostIds(Map<String, Object> args) {
        Object v = args == null ? null : args.get("hostIds");
        List<Long> out = new ArrayList<>();
        if (v instanceof List<?>) {
            List<?> list = (List<?>) v;
            for (Object o : list) {
                if (o instanceof Number) {
                    out.add(((Number) o).longValue());
                } else if (o instanceof String && !((String) o).isBlank()) {
                    try {
                        out.add(Long.parseLong(((String) o).trim()));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        return out;
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "\n...（过长已截断）";
    }
}
