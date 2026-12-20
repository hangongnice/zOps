package com.aiops.metric;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.MetricRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * 主机指标的查询接口：曲线数据、历史、设备、导出、设置与手动采集。
 *
 * <p>权限分三档，入口处一律先由 token 解出当前用户，再按主机判权：
 *   - 历史查询 / 设备 / 导出：{@code assertCanView}，团队只读成员也能看；
 *   - 手动采集（真实 SSH）：{@code assertCanUse}；
 *   - 修改设置 / 清空历史：{@code assertCanManageHost}。
 * 只凭 hostId 或角色都不能越过这三档。
 */
@RestController
@RequestMapping("/api/hosts/{hostId}/metrics")
public class MetricController {

    private final MetricRepositories.HostMetricRepo repo;
    private final HostService hostService;
    private final MetricCollectService collector;
    private final UserRepositories.UserRepo userRepo;
    private final MetricHistoryService history;
    private final MetricSettingsService settings;

    public MetricController(MetricRepositories.HostMetricRepo repo, HostService hostService,
                            MetricCollectService collector, UserRepositories.UserRepo userRepo,
                            MetricHistoryService history, MetricSettingsService settings) {
        this.repo = repo;
        this.hostService = hostService;
        this.collector = collector;
        this.userRepo = userRepo;
        this.history = history;
        this.settings = settings;
    }

    /**
     * 旧曲线接口，字段保持兼容。
     *
     * @param hours     回看小时数，默认 6，最多 168（保留期上限）
     * @param maxPoints 返回点数上限，默认 360；超出时等间距抽稀
     */
    @GetMapping
    public ApiResponse<MetricSeries> series(@PathVariable Long hostId,
                                            @RequestParam(defaultValue = "6") int hours,
                                            @RequestParam(defaultValue = "360") int maxPoints,
                                            HttpServletRequest req) {
        SysUser u = operator(req);
        Host h = hostService.require(hostId);
        hostService.assertCanView(h, u.getUsername());

        int hh = Math.max(1, Math.min(hours, MetricCollectService.RETENTION_DAYS * 24));
        int limit = Math.max(2, Math.min(maxPoints, 2000));
        Instant after = Instant.now().minus(java.time.Duration.ofHours(hh));
        List<HostMetric> rows = repo.findByHostIdAndCollectedAtAfterOrderByCollectedAtAsc(hostId, after);

        // 先在原始相邻样本上算速率，再做抽稀：否则抽稀点之间算出来的是区间平均，
        // 会被误当成瞬时峰值。抽稀保留首点与最新点。
        List<Point> all = new java.util.ArrayList<>(rows.size());
        HostMetric prev = null;
        for (HostMetric m : rows) {
            Double rxRate = null;
            Double txRate = null;
            if (prev != null && prev.getCollectedAt() != null && m.getCollectedAt() != null) {
                double secs = java.time.Duration.between(prev.getCollectedAt(), m.getCollectedAt())
                    .toMillis() / 1000.0;
                if (secs > 0) {
                    rxRate = rate(prev.getNetRxBytes(), m.getNetRxBytes(), secs);
                    txRate = rate(prev.getNetTxBytes(), m.getNetTxBytes(), secs);
                }
            }
            all.add(new Point(m.getCollectedAt().toString(), m.getCpuPct(), m.getMemPct(),
                m.getDiskPct(), m.getLoad1(), rxRate, txRate));
            prev = m;
        }
        List<Point> points = all.size() <= limit ? all : downsamplePoints(all, limit);
        // window.hours 保持旧接口的口径：回看几小时就是几小时（不做二次改写）
        return ApiResponse.ok(new MetricSeries(hostId, h.getName(), ResultWindow.of(hours, points.size()), points));
    }

    /** 新历史接口：显式时间窗 + 设备筛选 + 平均负载 / 磁盘 I/O 明细。 */
    @GetMapping("/history")
    public ApiResponse<MetricHistoryService.Series> history(@PathVariable Long hostId,
                                                            @RequestParam(required = false) String start,
                                                            @RequestParam(required = false) String end,
                                                            @RequestParam(required = false) Integer maxPoints,
                                                            @RequestParam(required = false) String disk,
                                                            @RequestParam(required = false) String network,
                                                            HttpServletRequest req) {
        SysUser u = operator(req);
        Host h = hostService.require(hostId);
        hostService.assertCanView(h, u.getUsername());

        MetricHistoryService.Query q = history.normalize(
            instant("start", start), instant("end", end), maxPoints, disk, network);
        return ApiResponse.ok(history.series(h, q));
    }

    /** 设备选项：来自已采集快照，不连 SSH。 */
    @GetMapping("/devices")
    public ApiResponse<MetricSettingsService.Devices> devices(@PathVariable Long hostId,
                                                               HttpServletRequest req) {
        SysUser u = operator(req);
        Host h = hostService.require(hostId);
        hostService.assertCanView(h, u.getUsername());
        return ApiResponse.ok(settings.devicesOf(hostId));
    }

    /** 采集设置：读数据库里的按主机配置 + 设备清单。 */
    @GetMapping("/settings")
    public ApiResponse<MetricSettingsService.SettingsView> settingsView(@PathVariable Long hostId,
                                                                      HttpServletRequest req) {
        SysUser u = operator(req);
        Host h = hostService.require(hostId);
        hostService.assertCanView(h, u.getUsername());
        var view = settings.view(hostId);
        boolean canManage = true;
        try {
            hostService.assertCanManageHost(h, u.getUsername());
        } catch (BizException e) {
            if (e.getCode() != 403) throw e;
            canManage = false;
        }
        return ApiResponse.ok(new MetricSettingsService.SettingsView(view.settings(), view.networks(),
            view.disks(), view.intervals(), view.minRetentionDays(), view.maxRetentionDays(), canManage));
    }

    /** 保存设置：一次写一条 JSON，校验在后端完成。 */
    @PutMapping("/settings")
    public ApiResponse<MetricSettingsService.Settings> saveSettings(
        @PathVariable Long hostId,
        @RequestBody MetricSettingsService.Settings body,
        HttpServletRequest req) {
        SysUser u = operator(req);
        Host h = hostService.require(hostId);
        hostService.assertCanManageHost(h, u.getUsername());
        long started = System.nanoTime();
        try {
            MetricSettingsService.Settings saved = settings.save(hostId, body);
            history.auditOperation(h, u.getUsername(), "保存监控设置", true,
                "间隔 " + saved.intervalSeconds() + " 秒 · 保留 " + saved.retentionDays()
                    + " 天 · 网卡 " + saved.network() + " · 磁盘 " + saved.disk(),
                elapsedMs(started));
            return ApiResponse.ok(saved);
        } catch (BizException e) {
            history.auditOperation(h, u.getUsername(), "保存监控设置", false,
                e.getMessage(), elapsedMs(started));
            throw e;
        }
    }

    /** 清空历史：只删这一台主机的指标行，需管理权限并写审计。 */
    @DeleteMapping("/history")
    public ApiResponse<Integer> clearHistory(@PathVariable Long hostId, HttpServletRequest req) {
        SysUser u = operator(req);
        Host h = hostService.require(hostId);
        hostService.assertCanManageHost(h, u.getUsername());
        return ApiResponse.ok(history.clear(h, u.getUsername()));
    }

    /**
     * 导出。授权与参数校验全部在写响应之前完成；文件名只用 hostId，
     * 不让主机名进入 Content-Disposition（防响应头注入）。
     */
    @GetMapping("/export")
    public void export(@PathVariable Long hostId,
                       @RequestParam(required = false) String start,
                       @RequestParam(required = false) String end,
                       @RequestParam(required = false) String format,
                       @RequestParam(required = false) List<String> metrics,
                       @RequestParam(required = false) String disk,
                       @RequestParam(required = false) String network,
                       HttpServletRequest req, HttpServletResponse res) throws IOException {
        SysUser u = operator(req);
        Host h = hostService.require(hostId);
        hostService.assertCanView(h, u.getUsername());

        MetricHistoryService.Format f = MetricHistoryService.parseFormat(format);
        MetricHistoryService.Query q = history.normalize(
            instant("start", start), instant("end", end), null, disk, network);
        MetricHistoryService.ExportOptions opts = history.normalizeMetrics(metrics, disk, network);
        long started = System.nanoTime();
        // 在写响应前固定窗口与最大 ID、校验行数，超限仍返回结构化错误。
        MetricHistoryService.Snapshot snapshot = history.prepareExport(h, q);

        res.setStatus(200);
        boolean zip = f == MetricHistoryService.Format.CSV && MetricHistoryService.multipleTables(opts);
        res.setContentType(zip ? "application/zip" : MetricHistoryService.contentType(f));
        String name = zip ? "host-" + hostId + "-metrics.zip" : MetricHistoryService.fileName(hostId, f);
        res.setHeader("Content-Disposition", "attachment; filename=\"" + name + "\"; filename*=UTF-8''"
            + URLEncoder.encode(name, StandardCharsets.UTF_8));
        res.setHeader("Cache-Control", "no-store");
        try (OutputStream out = res.getOutputStream()) {
            history.writePaged(h, q, opts, f, snapshot, out);
        }
        history.auditExport(h, u.getUsername(), q, opts, f, snapshot.count(), elapsedMs(started));
    }

    /** 立即采一轮（详情页刷新按钮）；离线返回 null，调用方按"采不到"提示。 */
    @PostMapping("/collect")
    public ApiResponse<Point> collect(@PathVariable Long hostId, HttpServletRequest req) {
        SysUser u = operator(req);
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, u.getUsername());
        HostMetric m = collector.collectNow(hostId, u.getUsername());
        if (m == null) {
            return ApiResponse.ok(null);
        }
        return ApiResponse.ok(new Point(m.getCollectedAt().toString(), m.getCpuPct(), m.getMemPct(),
            m.getDiskPct(), m.getLoad1(), null, null));
    }

    private static Instant instant(String name, String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw new BizException(400, "时间参数 " + name + " 必须是 ISO 时间，例如 2026-11-16T00:00:00Z");
        }
    }

    private static long elapsedMs(long started) {
        return Math.max(0L, (System.nanoTime() - started) / 1_000_000L);
    }

    private static Double rate(Long prev, Long cur, double seconds) {
        if (prev == null || cur == null || cur < prev) {
            return null;
        }
        return Math.round((cur - prev) / seconds * 100) / 100.0;
    }

    /** 等间距抽稀：保留首点与最新点，点数超过上限时按 (size-1)/(maxPoints-1) 取整。 */
    static List<HostMetric> downsample(List<HostMetric> rows, int maxPoints) {
        if (rows.size() <= maxPoints) {
            return rows;
        }
        List<HostMetric> out = new java.util.ArrayList<>(maxPoints);
        for (int i = 0; i < maxPoints; i++) {
            int index = (int) Math.round(i * (rows.size() - 1.0) / (maxPoints - 1));
            out.add(rows.get(Math.min(rows.size() - 1, index)));
        }
        return out;
    }

    /** 对已算好速率的点做同样的首尾保留抽稀。 */
    static List<Point> downsamplePoints(List<Point> rows, int maxPoints) {
        if (rows.size() <= maxPoints) {
            return rows;
        }
        List<Point> out = new java.util.ArrayList<>(maxPoints);
        for (int i = 0; i < maxPoints; i++) {
            int index = (int) Math.round(i * (rows.size() - 1.0) / (maxPoints - 1));
            out.add(rows.get(Math.min(rows.size() - 1, index)));
        }
        return out;
    }

    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }

    public record Point(String t, Double cpu, Double mem, Double disk, Double load1,
                        Double rxRate, Double txRate) {
    }

    public record MetricSeries(Long hostId, String hostName, ResultWindow window, List<Point> points) {
    }

    /** 让前端知道"要了几小时、实际给了几个点"，画空曲线时能说清是没数据还是没采到。 */
    public record ResultWindow(int hours, int points) {
        static ResultWindow of(int hours, int points) {
            return new ResultWindow(hours, points);
        }
    }
}
