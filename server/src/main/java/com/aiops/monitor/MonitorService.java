package com.aiops.monitor;

import com.aiops.alert.OpsAlert;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.host.HostSummaryRow;
import com.aiops.metric.HostMetric;
import com.aiops.metric.MetricSettingsService;
import com.aiops.repo.AlertRepositories;
import com.aiops.repo.MetricRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.config.SystemConfigService;
import com.aiops.common.BizException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 监控总览：把每台主机的在线状态、最新一次采样和未恢复告警数放在一起。
 *
 * <p>这一页只读数据库，不主动连主机——首屏要快。实时曲线与各主机行共用同一批采样，
 * 要立刻重新采一轮也在详情页。
 *
 * <p>新鲜度是这里的关键：探测或采集停止后，旧状态不能继续被当成“当前在线”。
 * 超窗口的探测状态返回 unknown，超窗口的指标返回 null，并明确标记 stale。
 *
 * <p>指标的新鲜度窗口按每台主机自己的采集间隔算：间隔被调大到 5 分钟或 10 分钟后，
 * 固定 3 分钟的窗口会让每一次正常采样都被判成过期。关掉采集的主机不再有新样本，
 * 它的最新值同样不算「当前」。
 */
@Service
public class MonitorService {

    /** 探测间隔默认 2 分钟；超过 5 分钟没有新结果就认为状态未知。 */
    static final Duration PROBE_STALE_AFTER = Duration.ofMinutes(5);
    /** 指标新鲜度的下限窗口：默认 1 分钟一采时，3 分钟没样本就是过期。 */
    static final Duration METRIC_STALE_AFTER = Duration.ofMinutes(3);

    /**
     * 一台主机的概览行。指标取不到或已过期时四个数值为 null，前端显示「—」；
     * {@code stale} 表示探测状态或指标已经超过新鲜度窗口。
     */
    public record HostSummary(Long hostId, String name, String address, String status,
                              String osDesc, String lastCheckAt, Double cpu, Double mem,
                              Double disk, Double load1, String collectedAt, long openAlerts,
                              boolean stale,
                              Double load5, Double load15,
                              Long memTotalBytes, Long memUsedBytes, Long memAvailableBytes,
                              Long swapTotalBytes, Long swapUsedBytes,
                              Long diskTotalBytes, Long diskUsedBytes,
                              String cpuModel, Integer cpuCores) {
    }

    public record MonitorSummary(int total, int online, int offline, int unknown,
                                 long openAlerts, List<HostSummary> hosts) {
    }

    private final HostService hostService;
    private final MetricRepositories.HostMetricRepo metricRepo;
    private final AlertRepositories.OpsAlertRepo alertRepo;
    private final UserRepositories.UserRepo users;
    private final SystemConfigService config;
    /** 按主机的采集设置（间隔、启停）；未装配时按默认窗口判断。 */
    private MetricSettingsService settings;

    private final Clock clock;
    private final MonitorReads<TrendKey, Trend> trends;
    private final MonitorReads<WindowKey, Measurements> windows;
    private TransactionOperations readLive = TransactionOperations.withoutTransaction();
    private TransactionOperations readTrend = TransactionOperations.withoutTransaction();

    @Autowired
    public MonitorService(HostService hostService, MetricRepositories.HostMetricRepo metricRepo,
                          AlertRepositories.OpsAlertRepo alertRepo, UserRepositories.UserRepo users,
                          SystemConfigService config) {
        this(hostService, metricRepo, alertRepo, users, config, Clock.systemUTC());
    }

    MonitorService(HostService hostService, MetricRepositories.HostMetricRepo metricRepo,
                   AlertRepositories.OpsAlertRepo alertRepo, UserRepositories.UserRepo users,
                   SystemConfigService config, Clock clock) {
        this.clock = clock;
        this.trends = new MonitorReads<>(clock, Duration.ofSeconds(5), 3, 12, 64_000,
            (key, result) -> key.ids().size() + result.points().size());
        this.windows = new MonitorReads<>(clock, Duration.ofSeconds(1), 6, 6, 200_000,
            (key, result) -> key.ids().size() + result.latest().size() + result.samples().size());
        this.hostService = hostService;
        this.metricRepo = metricRepo;
        this.alertRepo = alertRepo;
        this.users = users;
        this.config = config;
    }

    /** 只有负责加载的线程开启读事务。同一份实时数据的最新值与曲线使用同一数据库快照。 */
    @Autowired
    void setTransactionManager(PlatformTransactionManager manager) {
        readLive = readOnly(manager, 6);
        readTrend = readOnly(manager, 12);
    }

    private static TransactionTemplate readOnly(PlatformTransactionManager manager, int seconds) {
        TransactionTemplate transaction = new TransactionTemplate(manager);
        transaction.setReadOnly(true);
        transaction.setTimeout(seconds);
        return transaction;
    }

    /** 按主机设置需要应用上下文；单测构造路径不装配时按固定窗口判断。 */
    @Autowired(required = false)
    public void setSettings(MetricSettingsService settings) {
        this.settings = settings;
    }

    public record TrendPoint(Instant at, Double cpu, Double mem, Double disk, int hosts) {}
    public record Trend(Instant end, int secondsPerPoint, List<TrendPoint> points) {}

    public record Sample(Long hostId, Instant at, Double cpu, Double mem, Double disk) {}
    public record LiveSnapshot(Instant start, Instant end, MonitorSummary summary, List<Sample> samples) {}

    private static final long WINDOW_MS = 300_000L;
    private static final long OVERLAP_MS = 15_000L;
    private static final long QUERY_STEP_MS = 10_000L;

    private record TrendKey(List<Long> ids, int hours) {}
    private record WindowKey(List<Long> ids, boolean withSamples, long queryFrom) {}
    private record Measurements(Instant end, Map<Long, Latest> latest, List<Sample> samples) {}

    /** 仅缓存不可变的展示值，不保留实体、主机信息、设备快照或任何账号数据。 */
    private record Latest(Instant collectedAt, Double cpu, Double mem, Double disk,
                          Double load1, Double load5, Double load15,
                          Long memTotalBytes, Long memUsedBytes, Long memAvailableBytes,
                          Long swapTotalBytes, Long swapUsedBytes, Long diskTotalBytes, Long diskUsedBytes,
                          String cpuModel, Integer cpuCores) {
        Latest(HostMetric m) {
            this(m.getCollectedAt(), m.getCpuPct(), m.getMemPct(), m.getDiskPct(),
                m.getLoad1(), m.getLoad5(), m.getLoad15(), m.getMemTotalBytes(), m.getMemUsedBytes(),
                m.getMemAvailableBytes(), m.getSwapTotalBytes(), m.getSwapUsedBytes(),
                m.getDiskTotalBytes(), m.getDiskUsedBytes(), m.getCpuModel(), m.getCpuCores());
        }
    }

    public MonitorSummary summary(String operator) {
        return snapshot(operator, 0, false).summary();
    }

    /** 首次载入五分钟，增量重取上一轮的 15 秒，覆盖稍晚提交的同批主机。 */
    public LiveSnapshot live(String operator, long after) {
        return snapshot(operator, after, true);
    }

    private LiveSnapshot snapshot(String operator, long after, boolean withSamples) {
        List<HostSummaryRow> hosts = hostService.listVisibleSummaries(operator);
        Instant now = clock.instant();
        long cursor = after > 0 && after <= now.toEpochMilli() ? after : 0;
        if (hosts.isEmpty()) {
            return new LiveSnapshot(start(now, cursor), now,
                new MonitorSummary(0, 0, 0, 0, 0, List.of()), List.of());
        }
        Long userId = users.findByUsername(operator).orElseThrow(() -> new BizException(401, "账号不存在")).getId();
        List<Long> ids = hosts.stream().map(HostSummaryRow::id).distinct().sorted().toList();
        // 相近游标合并到同一个查询起点。仅向前多查不足 10 秒，响应仍从各自的精确游标开始。
        long queryFrom = cursor - OVERLAP_MS <= now.toEpochMilli() - WINDOW_MS
            ? 0 : Math.floorDiv(cursor - OVERLAP_MS, QUERY_STEP_MS) * QUERY_STEP_MS;
        WindowKey key = new WindowKey(ids, withSamples, queryFrom);
        Measurements data = windows.get(key, cursor, end ->
            readLive.execute(status -> loadWindow(key, end)));
        Instant start = start(data.end(), cursor);
        MonitorSummary summary = summarize(operator, userId, hosts, ids, data.latest());
        return new LiveSnapshot(start, data.end(), summary, from(data.samples(), start));
    }

    private static Instant start(Instant end, long cursor) {
        return Instant.ofEpochMilli(Math.max(end.toEpochMilli() - WINDOW_MS, cursor - OVERLAP_MS));
    }

    private Measurements loadWindow(WindowKey key, Instant end) {
        Map<Long, Latest> latest = new HashMap<>();
        for (HostMetric m : metricRepo.latestByHostIds(key.ids())) {
            latest.putIfAbsent(m.getHostId(), new Latest(m));
        }
        Instant from = Instant.ofEpochMilli(Math.max(end.toEpochMilli() - WINDOW_MS, key.queryFrom()));
        List<Sample> samples = key.withSamples() ? metricRepo.liveSamples(key.ids(), from, end).stream()
            .map(r -> new Sample((Long) r[0], (Instant) r[1], asDouble(r[2]), asDouble(r[3]), asDouble(r[4])))
            .toList() : List.of();
        return new Measurements(end, Map.copyOf(latest), samples);
    }

    /** 仓储按时间、ID 排序。查找第一个不早于 start 的样本，保留同一时刻的所有行。 */
    private static List<Sample> from(List<Sample> samples, Instant start) {
        int lo = 0;
        int hi = samples.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (samples.get(mid).at().isBefore(start)) lo = mid + 1;
            else hi = mid;
        }
        return lo == 0 ? samples : samples.subList(lo, samples.size());
    }

    public Trend trend(String operator, int hours) {
        if (hours != 1 && hours != 6 && hours != 24) {
            throw new BizException(400, "趋势时段仅支持 1、6、24 小时");
        }
        List<Long> ids = hostService.listVisibleIds(operator).stream().distinct().sorted().toList();
        if (ids.isEmpty()) return loadTrend(ids, hours, clock.instant());
        return trends.get(new TrendKey(ids, hours), 0, at ->
            readTrend.execute(status -> loadTrend(ids, hours, at)));
    }

    private Trend loadTrend(List<Long> ids, int hours, Instant at) {
        Instant end = at.truncatedTo(ChronoUnit.SECONDS);
        int bucket = hours * 60;
        List<TrendPoint> series = new ArrayList<>(60);
        for (int i = 59; i >= 0; i--) {
            series.add(new TrendPoint(end.minusSeconds((long) i * bucket), null, null, null, 0));
        }
        if (!ids.isEmpty()) {
            for (Object[] row : metricRepo.fleetTrend(ids, end.minusSeconds(hours * 3600L), end, bucket)) {
                int i = 59 - ((Number) row[0]).intValue();
                if (i >= 0 && i < 60) {
                    series.set(i, new TrendPoint(series.get(i).at(), asDouble(row[1]), asDouble(row[2]),
                            asDouble(row[3]), ((Number) row[4]).intValue()));
                }
            }
        }
        return new Trend(end, bucket, List.copyOf(series));
    }

    private static Double asDouble(Object n) {
        return n instanceof Number value ? value.doubleValue() : null;
    }

    private MonitorSummary summarize(String operator, Long userId, List<HostSummaryRow> hosts,
                                     List<Long> hostIds, Map<Long, Latest> latest) {
        // 同一组主机的未恢复告警数仍受账号和团队权限影响，不能与采样一起共享。
        Map<Long, Long> openByHost = new HashMap<>();
        for (Object[] row : alertRepo.countScopedOpenByHostIds(hostIds, operator, userId,
                !config.personalMode(), OpsAlert.STATUS_RESOLVED)) {
            openByHost.put((Long) row[0], ((Number) row[1]).longValue());
        }

        Map<Long, MetricSettingsService.Settings> policies = settings == null ? Map.of() : settings.getAll(hostIds);
        Instant now = clock.instant();
        List<HostSummary> rows = new ArrayList<>(hosts.size());
        int online = 0;
        int offline = 0;
        int unknown = 0;
        long openAlerts = 0;

        for (HostSummaryRow h : hosts) {
            long open = openByHost.getOrDefault(h.id(), 0L);
            openAlerts += open;
            boolean probeFresh = isFresh(now, h.lastCheckAt(), PROBE_STALE_AFTER);
            String status = probeFresh ? h.status() : Host.STATUS_UNKNOWN;
            Latest m = latest.get(h.id());
            MetricSettingsService.Settings s = policies.getOrDefault(h.id(), DEFAULT_POLICY);
            // 关掉采集的主机不会再有新样本，它的最新值不能当成「当前」。
            boolean metricFresh = s.enabled() && m != null
                && isFresh(now, m.collectedAt(), metricWindow(s));
            boolean stale = !probeFresh || (m != null && !metricFresh);

            if (Host.STATUS_ONLINE.equals(status)) {
                online++;
            } else if (Host.STATUS_OFFLINE.equals(status)) {
                offline++;
            } else {
                unknown++;
            }
            rows.add(new HostSummary(
                h.id(), h.name(), h.host() + ":" + h.port(), status,
                h.osDesc(), h.lastCheckAt() == null ? null : h.lastCheckAt().toString(),
                metricFresh ? m.cpu() : null,
                metricFresh ? m.mem() : null,
                metricFresh ? m.disk() : null,
                metricFresh ? m.load1() : null,
                m == null || m.collectedAt() == null ? null : m.collectedAt().toString(),
                open, stale,
                metricFresh ? m.load5() : null,
                metricFresh ? m.load15() : null,
                metricFresh ? m.memTotalBytes() : null,
                metricFresh ? m.memUsedBytes() : null,
                metricFresh ? m.memAvailableBytes() : null,
                metricFresh ? m.swapTotalBytes() : null,
                metricFresh ? m.swapUsedBytes() : null,
                metricFresh ? m.diskTotalBytes() : null,
                metricFresh ? m.diskUsedBytes() : null,
                metricFresh ? m.cpuModel() : null,
                metricFresh ? m.cpuCores() : null));
        }
        return new MonitorSummary(rows.size(), online, offline, unknown, openAlerts, rows);
    }

    private static final MetricSettingsService.Settings DEFAULT_POLICY =
        new MetricSettingsService.Settings(true, 7, 10, MetricSettingsService.ALL, MetricSettingsService.ALL);

    /**
     * 指标新鲜度窗口：至少 {@link #METRIC_STALE_AFTER}，
     * 采集间隔调大时按「两倍间隔 + 半分钟」放宽。
     *
     * <p>固定 3 分钟的窗口会让间隔 5 分钟的主机每一次正常采样都被判过期。
     */
    static Duration metricWindow(MetricSettingsService.Settings s) {
        if (s == null) {
            return METRIC_STALE_AFTER;
        }
        long byInterval = s.intervalSeconds() * 2L + 30L;
        long byFloor = METRIC_STALE_AFTER.toSeconds();
        return Duration.ofSeconds(Math.max(byFloor, byInterval));
    }

    /** 时间点存在且距今不超过窗口才算新鲜；未来时间点也按新鲜处理（时钟偏差）。 */
    static boolean isFresh(Instant now, Instant at, Duration maxAge) {
        if (at == null) {
            return false;
        }
        return Duration.between(at, now).compareTo(maxAge) <= 0;
    }
}
