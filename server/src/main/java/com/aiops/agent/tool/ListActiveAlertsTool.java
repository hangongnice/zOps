package com.aiops.agent.tool;

import com.aiops.alert.AlertDiagnosis;
import com.aiops.alert.AlertEngine;
import com.aiops.alert.AlertPriority;
import com.aiops.alert.OpsAlert;
import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.AlertRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.user.IdentityPolicy;
import com.aiops.user.SysUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** 查询当前账号可见的运维告警及已生成的 AI 诊断摘要（严格只读）。 */
@Component
public class ListActiveAlertsTool implements AgentTool {
    public static final String NAME = "list_active_alerts";
    private static final Set<String> VALID_STATUS = Set.of(
        OpsAlert.STATUS_OPEN, OpsAlert.STATUS_ACK, OpsAlert.STATUS_RESOLVED, "all");

    private final AlertRepositories.OpsAlertRepo alertRepo;
    private final AlertRepositories.AlertDiagnosisRepo diagnosisRepo;
    private final HostService hostService;
    private final UserRepositories.UserRepo userRepo;
    private final SystemConfigService config;
    @Autowired(required = false)
    private IdentityPolicy identity;

    public ListActiveAlertsTool(AlertRepositories.OpsAlertRepo alertRepo,
                                AlertRepositories.AlertDiagnosisRepo diagnosisRepo,
                                HostService hostService,
                                UserRepositories.UserRepo userRepo,
                                SystemConfigService config) {
        this.alertRepo = alertRepo;
        this.diagnosisRepo = diagnosisRepo;
        this.hostService = hostService;
        this.userRepo = userRepo;
        this.config = config;
    }

    @Override public String name() { return NAME; }

    @Override
    public String description() {
        return """
            查询告警中心里当前账号有权查看的告警列表，以及已有的 AI 诊断结论。
            支持按主机（hostId）、状态（open/ack/resolved/all，默认 open）和级别（P0/P1/P2/P3/critical/warning）筛选。
            用户询问"有哪些告警""最近报警原因""某台机器报警了吗"时，优先调用此工具。
            """;
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "hostId", Map.of("type", "integer", "description", "可选：只看某台主机的告警"),
            "status", Map.of("type", "string", "description", "可选：open（默认未处理）、ack（已确认）、resolved（已恢复）、all（全部）"),
            "level", Map.of("type", "string", "description", "可选：P0、P1、P2、P3、critical 或 warning"),
            "limit", Map.of("type", "integer", "description", "可选：最多返回条数，1 到 30，默认 15")
        );
    }

    @Override public List<String> requiredParams() { return List.of(); }
    @Override public boolean readOnly() { return true; }

    @Override
    public String guardKey(Map<String, Object> args) {
        return NAME + "::" + ToolContext.str(args, "hostId") + "|"
            + ToolContext.str(args, "status") + "|" + ToolContext.str(args, "level");
    }

    @Override
    public String execute(Map<String, Object> args, ToolContext ctx) {
        if (ctx == null || ctx.operator() == null || ctx.operator().isBlank()) {
            return "无法识别当前操作者身份，无法查询告警。";
        }
        SysUser user = userRepo.findByUsername(ctx.operator()).orElse(null);
        if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
            return "当前账号不可用，无法查询告警。";
        }

        String rawStatus = ToolContext.str(args, "status");
        String status = (rawStatus == null || rawStatus.isBlank()) ? OpsAlert.STATUS_OPEN : rawStatus.trim().toLowerCase();
        if (!VALID_STATUS.contains(status)) {
            return "不支持的 status 参数：" + status + "（仅支持 open / ack / resolved / all）。";
        }
        String queryStatus = "all".equals(status) ? null : status;

        String rawLevel = ToolContext.str(args, "level");
        String level = (rawLevel == null || rawLevel.isBlank()) ? null : rawLevel.trim();
        if (level != null && !AlertPriority.FILTERS.contains(level)) {
            return "不支持的 level 参数：" + level + "（仅支持 P0 / P1 / P2 / P3 / critical / warning）。";
        }

        int limit = 15;
        Object rawLimit = args == null ? null : args.get("limit");
        if (rawLimit instanceof Number n) limit = Math.max(1, Math.min(30, n.intValue()));

        Long requestedHostId = null;
        if (args != null && args.get("hostId") != null) {
            requestedHostId = ctx.resolveHostId(args);
        }
        if (requestedHostId != null && !ctx.isHostAllowed(requestedHostId)) {
            return "主机 " + requestedHostId + " 不在当前排查允许的范围内。";
        }

        boolean admin = identity != null
            ? identity.isPlatformAdmin(user)
            : SysUser.ROLE_ADMIN.equals(user.getRole());

        List<OpsAlert> rows;
        PageRequest page = PageRequest.of(0, limit);
        if (requestedHostId != null) {
            try {
                Host h = hostService.require(requestedHostId);
                if (!admin) hostService.assertCanView(h, user.getUsername());
            } catch (BizException e) {
                return "无权查看主机 " + requestedHostId + " 的告警：" + e.getMessage();
            }
            if (admin) {
                rows = alertRepo.findByHostIdOrderByLastAtDesc(requestedHostId, page).stream()
                    .filter(a -> queryStatus == null || queryStatus.equals(a.getStatus()))
                    .filter(a -> level == null || level.equals(a.getLevel()) || level.equals(a.getPriority()))
                    .toList();
            } else {
                rows = alertRepo.findScopedVisible(List.of(requestedHostId), user.getUsername(), user.getId(),
                    !config.personalMode(), requestedHostId, queryStatus, level, page);
            }
        } else if (admin && ctx.hostScope() == null) {
            rows = alertRepo.findGlobalMatching(queryStatus, level, page);
        } else {
            List<Long> hostIds = hostService.listVisibleIds(user.getUsername()).stream()
                .filter(id -> ctx.hostScope() == null || ctx.hostScope().contains(id))
                .toList();
            if (hostIds.isEmpty()) {
                return "当前范围内没有可查看的主机，因此没有告警记录。";
            }
            rows = alertRepo.findScopedVisible(hostIds, user.getUsername(), user.getId(),
                !config.personalMode(), null, queryStatus, level, page);
        }

        if (rows.isEmpty()) {
            return "当前筛选条件下没有告警记录（状态=" + status
                + (requestedHostId != null ? "，hostId=" + requestedHostId : "") + "）。";
        }

        Map<Long, AlertDiagnosis.View> diagMap = diagnosisRepo == null ? Map.of()
            : diagnosisRepo.findByUserIdAndAlertIdIn(user.getId(), rows.stream().map(OpsAlert::getId).toList())
                .stream().collect(Collectors.toMap(AlertDiagnosis::alertId, AlertDiagnosis::view, (a, b) -> a));

        StringBuilder sb = new StringBuilder("共查询到 ").append(rows.size()).append(" 条告警：\n\n");
        for (OpsAlert a : rows) {
            String unit = "load1".equals(a.getMetric()) ? "" : "%";
            AlertPriority p = AlertPriority.parse(a.getPriority());
            sb.append("- #").append(a.getId())
              .append(" [").append(p.name()).append(' ').append(p.label()).append(']')
              .append(" [").append(a.getStatus()).append("] ")
              .append(a.getHostName()).append(" (hostId=").append(a.getHostId()).append(") · ")
              .append(a.getRuleName()).append('\n');
            sb.append("  指标：").append(AlertEngine.metricText(a.getMetric()))
              .append(' ').append(a.getValue()).append(unit)
              .append("（阈值 ").append(a.getThreshold()).append(unit)
              .append("，连续触发 ").append(a.getFireCount()).append(" 次）\n");
            sb.append("  首次触发：").append(a.getFirstAt()).append("，最近更新：").append(a.getLastAt()).append('\n');
            AlertDiagnosis.View diag = diagMap.get(a.getId());
            if (diag != null && diag.summary() != null && !diag.summary().isBlank()) {
                sb.append("  已有AI诊断（").append(diag.status()).append("）：").append(diag.summary()).append('\n');
            }
        }
        return sb.toString();
    }
}
