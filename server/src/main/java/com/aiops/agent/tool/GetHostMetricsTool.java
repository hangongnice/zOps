package com.aiops.agent.tool;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostSummaryRow;
import com.aiops.host.HostService;
import com.aiops.metric.HostMetric;
import com.aiops.repo.MetricRepositories;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 查询主机的最新监控指标快照或近期趋势（CPU/内存/磁盘/负载，严格只读）。 */
@Component
public class GetHostMetricsTool implements AgentTool {
    public static final String NAME = "get_host_metrics";
    private static final int MAX_HOSTS = 15;

    private final HostService hostService;
    private final MetricRepositories.HostMetricRepo metricRepo;

    public GetHostMetricsTool(HostService hostService, MetricRepositories.HostMetricRepo metricRepo) {
        this.hostService = hostService;
        this.metricRepo = metricRepo;
    }

    @Override public String name() { return NAME; }

    @Override
    public String description() {
        return """
            从平台监控库读取主机最新的 CPU、内存、Swap、磁盘使用率与系统负载（1/5/15 分钟）快照，无需连 SSH。
            指定 hostId 时可返回最近 1~5 次采样趋势；不指定 hostId 且未锁定单机时，返回当前可见主机的最新指标总览。
            """;
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "hostId", Map.of("type", "integer", "description", "可选：目标主机 ID；不填则查看默认主机或全部可见主机"),
            "samples", Map.of("type", "integer", "description", "可选：查询单台主机时返回的最近采样条数（1~5，默认 1）")
        );
    }

    @Override public List<String> requiredParams() { return List.of(); }
    @Override public boolean readOnly() { return true; }

    @Override
    public String guardKey(Map<String, Object> args) {
        return NAME + "::" + ToolContext.str(args, "hostId") + "|" + ToolContext.str(args, "samples");
    }

    @Override
    public String execute(Map<String, Object> args, ToolContext ctx) {
        if (ctx == null || ctx.operator() == null || ctx.operator().isBlank()) {
            return "无法识别当前操作者身份，无法查询监控指标。";
        }
        Long hostId = ctx.resolveHostId(args);
        int samples = 1;
        Object rawSamples = args == null ? null : args.get("samples");
        if (rawSamples instanceof Number n) samples = Math.max(1, Math.min(5, n.intValue()));

        if (hostId != null) {
            if (!ctx.isHostAllowed(hostId)) {
                return "主机 " + hostId + " 不在当前排查允许的范围内。";
            }
            Host host;
            try {
                host = hostService.require(hostId);
                hostService.assertCanView(host, ctx.operator());
            } catch (BizException e) {
                return "无权查看主机 " + hostId + " 的监控指标：" + e.getMessage();
            }
            List<HostMetric> list = samples > 1
                ? metricRepo.recent(hostId, samples)
                : metricRepo.findFirstByHostIdOrderByCollectedAtDesc(hostId).map(List::of).orElse(List.of());
            if (list.isEmpty()) {
                return "主机 " + host.getName() + "（hostId=" + hostId + "）暂无监控采样数据。";
            }
            StringBuilder sb = new StringBuilder("主机 ")
                .append(host.getName()).append("（hostId=").append(hostId).append("，").append(host.getHost())
                .append("）最近 ").append(list.size()).append(" 条监控采样：\n\n");
            for (HostMetric m : list) {
                sb.append(formatSample(m)).append('\n');
            }
            return sb.toString();
        }

        List<HostSummaryRow> visible = new ArrayList<>(hostService.listVisibleSummaries(ctx.operator()));
        if (ctx.hostScope() != null) {
            visible.removeIf(h -> !ctx.hostScope().contains(h.id()));
        }
        if (visible.isEmpty()) {
            return "当前没有可查看的主机。";
        }
        List<HostSummaryRow> shown = visible.size() > MAX_HOSTS ? visible.subList(0, MAX_HOSTS) : visible;
        List<Long> ids = shown.stream().map(HostSummaryRow::id).toList();
        Map<Long, HostMetric> latest = new LinkedHashMap<>();
        for (HostMetric m : metricRepo.latestByHostIds(ids)) {
            latest.putIfAbsent(m.getHostId(), m);
        }
        StringBuilder sb = new StringBuilder("监控指标总览（共 ").append(visible.size()).append(" 台");
        if (visible.size() > shown.size()) sb.append("，显示前 ").append(shown.size()).append(" 台");
        sb.append("）：\n\n");
        for (HostSummaryRow h : shown) {
            HostMetric m = latest.get(h.id());
            sb.append("- ").append(h.name()).append(" (hostId=").append(h.id()).append(", ").append(h.host()).append(")：");
            if (m == null) {
                sb.append("暂无采样\n");
            } else {
                sb.append(formatCompact(m)).append('\n');
            }
        }
        return sb.toString();
    }

    private static String formatCompact(HostMetric m) {
        return String.format(Locale.ROOT, "CPU %s | 内存 %s | 磁盘 %s | 负载1m %s（采样时间 %s）",
            pct(m.getCpuPct()), pct(m.getMemPct()), pct(m.getDiskPct()), num(m.getLoad1()), m.getCollectedAt());
    }

    private static String formatSample(HostMetric m) {
        StringBuilder sb = new StringBuilder();
        sb.append("- 采样时间：").append(m.getCollectedAt()).append('\n');
        sb.append("  CPU：").append(pct(m.getCpuPct()));
        if (m.getCpuCores() != null) sb.append("（").append(m.getCpuCores()).append(" 核）");
        sb.append(" | 负载：").append(num(m.getLoad1())).append(" / ").append(num(m.getLoad5())).append(" / ").append(num(m.getLoad15())).append('\n');
        sb.append("  内存：").append(pct(m.getMemPct()));
        if (m.getMemUsedBytes() != null && m.getMemTotalBytes() != null) {
            sb.append("（").append(gib(m.getMemUsedBytes())).append(" / ").append(gib(m.getMemTotalBytes())).append(" GiB）");
        }
        if (m.getSwapTotalBytes() != null && m.getSwapTotalBytes() > 0 && m.getSwapUsedBytes() != null) {
            sb.append(" | Swap：").append(gib(m.getSwapUsedBytes())).append(" / ").append(gib(m.getSwapTotalBytes())).append(" GiB");
        }
        sb.append('\n');
        sb.append("  磁盘：").append(pct(m.getDiskPct()));
        if (m.getDiskUsedBytes() != null && m.getDiskTotalBytes() != null) {
            sb.append("（").append(gib(m.getDiskUsedBytes())).append(" / ").append(gib(m.getDiskTotalBytes())).append(" GiB）");
        }
        return sb.toString();
    }

    private static String pct(Double v) { return v == null ? "N/A" : String.format(Locale.ROOT, "%.1f%%", v); }
    private static String num(Double v) { return v == null ? "N/A" : String.format(Locale.ROOT, "%.2f", v); }
    private static String gib(Long b) { return String.format(Locale.ROOT, "%.2f", b / (1024.0 * 1024.0 * 1024.0)); }
}
