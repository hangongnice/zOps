package com.aiops.gateway;

import com.aiops.agent.AgentRunService;
import com.aiops.agent.TaskMode;
import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.agent.tool.GetHostMetricsTool;
import com.aiops.agent.tool.ListActiveAlertsTool;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostSummaryRow;
import com.aiops.host.HostService;
import com.aiops.user.SysUser;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 消息网关斜杠命令路由层：
 * 在调用大模型之前直接处理控制类与快捷查询命令，零延迟、零模型 Token 消耗。
 */
@Component
public class GatewayCommandRouter {
    private static final Set<String> URGENT_COMMANDS = Set.of(
        "/yes", "/approve", "/agree", "/no", "/reject", "/deny",
        "/cancel", "/stop", "/status", "/approvals"
    );

    private final HostService hostService;
    private final GatewayThreadService threadService;
    private final AgentRunService agentRun;
    private final GatewayApprovalBridge approvalBridge;
    private final ListActiveAlertsTool alertsTool;
    private final GetHostMetricsTool metricsTool;

    public GatewayCommandRouter(HostService hostService, GatewayThreadService threadService,
                                AgentRunService agentRun, GatewayApprovalBridge approvalBridge,
                                ListActiveAlertsTool alertsTool, GetHostMetricsTool metricsTool) {
        this.hostService = hostService;
        this.threadService = threadService;
        this.agentRun = agentRun;
        this.approvalBridge = approvalBridge;
        this.alertsTool = alertsTool;
        this.metricsTool = metricsTool;
    }

    /** 审批确认、中止与状态查询必须走加急通道，避免被阻塞等待审批的 Agent 队列死锁。 */
    public static boolean isUrgentControl(String text) {
        if (text == null) return false;
        String trimmed = text.trim();
        if (!trimmed.startsWith("/")) return false;
        String cmd = trimmed.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        return URGENT_COMMANDS.contains(cmd);
    }

    /** 若消息命中斜杠命令则返回立即回复正文，否则返回 empty 交由 Agent 执行。 */
    public Optional<String> tryHandle(GatewayAccount account, SysUser owner, GatewayThread thread, String rawText) {
        if (rawText == null) return Optional.empty();
        String trimmed = rawText.trim();
        if ("帮助".equals(trimmed) || "/help".equalsIgnoreCase(trimmed)) {
            return Optional.of(helpText(thread));
        }
        if (!trimmed.startsWith("/")) return Optional.empty();

        String[] parts = trimmed.split("\\s+", 3);
        String cmd = parts[0].toLowerCase(Locale.ROOT);
        String arg1 = parts.length > 1 ? parts[1].trim() : "";
        String arg2 = parts.length > 2 ? parts[2].trim() : "";

        return switch (cmd) {
            case "/hosts" -> Optional.of(handleHosts(owner, thread));
            case "/use", "/bind" -> Optional.of(handleUse(account, owner, thread, arg1));
            case "/alerts" -> Optional.of(handleAlerts(owner, thread, arg1));
            case "/metrics" -> Optional.of(handleMetrics(owner, thread, arg1));
            case "/approvals" -> Optional.of(approvalBridge.listPendingSummary(account, thread, owner));
            case "/yes", "/approve", "/agree" -> Optional.of(approvalBridge.resolve(account, thread.sender, thread.thread, owner, arg1, true, arg2).message());
            case "/no", "/reject", "/deny" -> Optional.of(approvalBridge.resolve(account, thread.sender, thread.thread, owner, arg1, false, arg2).message());
            case "/mode" -> Optional.of(handleMode(account, owner, thread, arg1));
            case "/new", "/reset" -> Optional.of(handleReset(account, thread));
            case "/status" -> Optional.of(handleStatus(owner, thread));
            case "/cancel", "/stop" -> Optional.of(handleCancel(thread));
            default -> Optional.of("未识别命令 " + cmd + "。发送 /help 查看支持的运维指令。");
        };
    }

    private String helpText(GatewayThread thread) {
        String currentHost = thread.hostId == null ? "未指定" : ("#" + thread.hostId);
        return """
            【OpsMind 运维助手指令】
            当前绑定主机：%s | 模式：%s

            • /hosts — 查看可用主机列表
            • /use <ID或名称> — 绑定默认目标主机（/use clear 清除）
            • /alerts [all] — 查看当前未恢复告警
            • /metrics [hostId] — 查看主机监控快照
            • /approvals — 查看待审批操作单
            • /yes <编号> / /no <编号> [理由] — 同意或拒绝审批
            • /mode [diagnose|deploy] — 查看或切换只读排查/部署模式
            • /status — 查看当前会话与运行状态
            • /cancel — 中止正在进行的排查
            • /new — 开启新会话（清空对话上下文）

            直接发送自然语言（或图片/语音）即可排查主机、查询告警、监控、发布与网站集群状态。
            """.formatted(currentHost, thread.taskMode);
    }

    private String handleHosts(SysUser owner, GatewayThread thread) {
        List<HostSummaryRow> hosts = hostService.listVisibleSummaries(owner.getUsername());
        if (hosts.isEmpty()) return "当前账号下还没有接入任何主机，请先到 Web 端「主机管理」添加。";
        StringBuilder sb = new StringBuilder("可用主机（共 ").append(hosts.size()).append(" 台）：\n");
        for (HostSummaryRow h : hosts.stream().limit(20).toList()) {
            boolean selected = thread.hostId != null && thread.hostId.equals(h.id());
            sb.append(selected ? "▶ " : "- ")
              .append("#").append(h.id()).append(' ').append(h.name())
              .append(" (").append(h.host()).append(':').append(h.port()).append(")");
            if (selected) sb.append(" [当前绑定]");
            sb.append('\n');
        }
        sb.append("\n发送 /use <主机ID或名称> 可切换默认主机。");
        return sb.toString();
    }

    private String handleUse(GatewayAccount account, SysUser owner, GatewayThread thread, String target) {
        if (target.isEmpty()) {
            if (thread.hostId == null) return "当前未绑定默认主机。用法：/use <主机ID或名称>（发送 /hosts 查看清单）。";
            String name = hostService.find(thread.hostId).map(Host::getName).orElse("已删除");
            return "当前已绑定主机：#" + thread.hostId + " " + name + "。发送 /use clear 可解除绑定。";
        }
        if ("clear".equalsIgnoreCase(target) || "none".equalsIgnoreCase(target) || "off".equalsIgnoreCase(target)) {
            threadService.bindHost(account.id(), account.generation(), thread.sender, thread.thread, null);
            return "已清除当前默认主机绑定。";
        }
        List<HostSummaryRow> visible = hostService.listVisibleSummaries(owner.getUsername());
        HostSummaryRow matched = null;
        if (target.chars().allMatch(Character::isDigit)) {
            long id = Long.parseLong(target);
            matched = visible.stream().filter(h -> h.id().equals(id)).findFirst().orElse(null);
        }
        if (matched == null) {
            matched = visible.stream().filter(h -> target.equalsIgnoreCase(h.name())).findFirst().orElse(null);
        }
        if (matched == null) {
            String lower = target.toLowerCase(Locale.ROOT);
            List<HostSummaryRow> fuzzy = visible.stream()
                .filter(h -> h.name().toLowerCase(Locale.ROOT).contains(lower) || h.host().contains(lower))
                .toList();
            if (fuzzy.size() == 1) matched = fuzzy.get(0);
            else if (fuzzy.size() > 1) {
                return "匹配到多台主机，请使用主机 ID 精确指定：\n" + fuzzy.stream().limit(8)
                    .map(h -> "- #" + h.id() + " " + h.name() + " (" + h.host() + ")")
                    .reduce((a, b) -> a + "\n" + b).orElse("");
            }
        }
        if (matched == null) return "未找到你有权访问的主机「" + target + "」，请发送 /hosts 查看列表。";
        threadService.bindHost(account.id(), account.generation(), thread.sender, thread.thread, matched.id());
        return "已绑定默认主机：#" + matched.id() + " " + matched.name() + " (" + matched.host() + ")。";
    }

    private String handleAlerts(SysUser owner, GatewayThread thread, String filter) {
        String status = "all".equalsIgnoreCase(filter) ? "all" : "open";
        ToolContext ctx = new ToolContext(owner.getUsername(), thread.hostId);
        return alertsTool.execute(Map.of("status", status, "limit", 10), ctx);
    }

    private String handleMetrics(SysUser owner, GatewayThread thread, String hostArg) {
        Long hostId = thread.hostId;
        if (!hostArg.isEmpty() && hostArg.chars().allMatch(Character::isDigit)) {
            hostId = Long.parseLong(hostArg);
        }
        ToolContext ctx = new ToolContext(owner.getUsername(), hostId);
        return metricsTool.execute(hostId == null ? Map.of() : Map.of("hostId", hostId), ctx);
    }

    private String handleMode(GatewayAccount account, SysUser owner, GatewayThread thread, String modeArg) {
        if (modeArg.isEmpty()) {
            return "当前模式：" + thread.taskMode + "（DIAGNOSE=只读排查，DEPLOY=允许按审批规则变更）。\n用法：/mode diagnose 或 /mode deploy";
        }
        TaskMode next;
        if ("diagnose".equalsIgnoreCase(modeArg) || "readonly".equalsIgnoreCase(modeArg) || "只读".equals(modeArg)) {
            next = TaskMode.DIAGNOSE;
        } else if ("deploy".equalsIgnoreCase(modeArg) || "部署".equals(modeArg)) {
            next = TaskMode.DEPLOY;
        } else {
            return "不支持的模式「" + modeArg + "」，请使用 /mode diagnose 或 /mode deploy。";
        }
        threadService.setTaskMode(account.id(), account.generation(), thread.sender, thread.thread, next);
        return next == TaskMode.DEPLOY
            ? "已切换为 DEPLOY（部署模式）。危险与受控写操作仍会严格经过平台护栏与确认审批。"
            : "已切换为 DIAGNOSE（只读排查模式）。";
    }

    private String handleReset(GatewayAccount account, GatewayThread thread) {
        if (thread.agentSessionId != null && agentRun.isRunning(thread.agentSessionId)) {
            try { agentRun.cancel(thread.agentSessionId); } catch (BizException ignored) {}
        }
        threadService.resetSession(account.id(), account.generation(), thread.sender, thread.thread);
        return "已重置对话上下文，下一条消息将开启新的排查会话（当前主机绑定保留）。";
    }

    private String handleStatus(SysUser owner, GatewayThread thread) {
        String hostLabel = thread.hostId == null ? "未绑定"
            : hostService.find(thread.hostId).map(h -> "#" + h.getId() + " " + h.getName()).orElse("#" + thread.hostId);
        boolean running = thread.agentSessionId != null && agentRun.isRunning(thread.agentSessionId);
        var pending = thread.agentSessionId == null ? null : agentRun.pendingApproval(thread.agentSessionId);
        StringBuilder sb = new StringBuilder();
        sb.append("【当前会话状态】\n")
          .append("• 绑定账号：").append(owner.getUsername()).append('\n')
          .append("• 默认主机：").append(hostLabel).append('\n')
          .append("• 任务模式：").append(thread.taskMode).append('\n')
          .append("• 关联会话：").append(thread.agentSessionId == null ? "尚未创建" : ("#" + thread.agentSessionId)).append('\n')
          .append("• 执行状态：").append(running ? (pending != null ? "等待审批确认" : "正在执行排查") : "空闲");
        if (pending != null) {
            var codes = approvalBridge.activeTicketsForSession(thread.agentSessionId);
            sb.append("\n• 待审批命令：").append(pending.get("command"));
            if (!codes.isEmpty()) {
                String code = codes.get(0).code();
                sb.append("\n• 请回复 /yes ").append(code).append(" 同意，或 /no ").append(code).append(" 拒绝");
            }
        }
        return sb.toString();
    }

    private String handleCancel(GatewayThread thread) {
        if (thread.agentSessionId == null || !agentRun.isRunning(thread.agentSessionId)) {
            return "当前没有正在运行的排查任务。";
        }
        try {
            agentRun.cancel(thread.agentSessionId);
            return "已发送中止信号，正在停止当前排查任务（会话 #" + thread.agentSessionId + "）。";
        } catch (BizException e) {
            return "中止失败：" + e.getMessage();
        }
    }
}
