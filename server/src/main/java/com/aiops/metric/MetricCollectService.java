package com.aiops.metric;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.config.SystemConfigService;
import com.aiops.config.DistributedLeaseService;
import com.aiops.config.DistributedLeaseService.LeaseHandle;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.metric.HostPollScheduler.Outcome;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.MetricRepositories;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * 主机指标采集。
 *
 * <p>为什么复用 {@link SshExecutor} 而不在目标机装 agent：
 * 平台的定位是「不改变被管机器」，装 agent 会引入部署、升级、权限三件事，
 * 而 /proc 里的数据本来就是所有人可读的。代价是每轮一次 SSH 连接，
 * 每台主机的采样周期从真实尝试时刻计算，工作池按到期顺序补位。
 *
 * <p>为什么一次会话跑完整条命令：每台主机一次建连成本远高于命令本身，
 * 分五次取五项指标会让采集窗口被连接开销拉长，曲线也就跟着失真。
 *
 * <p>采集不走 CommandGuard：这里执行的是平台自己写死的只读命令，
 * 不存在用户输入，护栏针对的是"人/模型让它执行什么"。设备名只作为
 * {@code /proc/diskstats} 的解析结果出现，不会被拼进命令。
 */
@Service
public class MetricCollectService {
    private static final Logger log = LoggerFactory.getLogger(MetricCollectService.class);

    public static final String KEY_METRIC_ENABLED = "ops.metric_enabled";
    /** 手动采集写审计时的固定类别；后台批量采集不逐条写审计。 */
    private static final String AUDIT_KIND_COLLECT = "主机指标采集";
    /** 未单独设置保留期时的天数。 */
    public static final int RETENTION_DAYS = 7;
    @Value("${aiops.metric.startup-spread-ms:10000}")
    private long startupSpreadMs = 10_000;

    /**
     * 一条命令取齐全部指标。
     *
     * <p>{@code sleep 1} 是必须的：/proc/stat 只有累计值，单次读取算不出瞬时使用率，
     * 必须在同一会话里取两次再作差，否则要跨两轮采集才能算，曲线会错位一格。
     */
    static final String COLLECT_COMMAND = String.join("; ",
        "echo @@CPU1", "head -n1 /proc/stat",
        "sleep 1", "echo @@CPU2", "head -n1 /proc/stat",
        "echo @@MEM", "grep -E '^(MemTotal|MemAvailable|SwapTotal|SwapFree):' /proc/meminfo",
        "echo @@DISK", "df -P / | tail -n1",
        "echo @@DISKB", "df -P -B1 / | tail -n1",
        "echo @@CPUMODEL", "grep -m1 'model name' /proc/cpuinfo | cut -d: -f2-",
        "echo @@CPUCORES", "nproc 2>/dev/null",
        "echo @@LOAD", "cat /proc/loadavg",
        "echo @@NET", "cat /proc/net/dev | tail -n +3",
        "echo @@DISKSTATS", "cat /proc/diskstats",
        "echo @@BLOCKS", "ls /sys/block 2>/dev/null");

    private final HostRepositories.HostRepo hostRepo;
    private final MetricRepositories.HostMetricRepo metricRepo;
    private final HostService hostService;
    private final SshExecutor ssh;
    private final SshReadGate gate;
    private final SystemConfigService config;
    private final com.aiops.alert.AlertEngine alertEngine;
    private final AuditQueryService audit;
    /** 按主机的采集设置；单测直接构造时为空，按默认值跑。 */
    private MetricSettingsService settings;
    @Autowired(required = false)
    private DistributedLeaseService leases;
    private final ThreadPoolExecutor pool;
    private final HostPollScheduler scheduler;
    /** 只有真正获准尝试时才更新时间，忙碌与拒绝不计入间隔。 */
    private final Map<Long, Instant> lastAttempt = new ConcurrentHashMap<>();

    public MetricCollectService(HostRepositories.HostRepo hostRepo,
                                MetricRepositories.HostMetricRepo metricRepo,
                                HostService hostService, SshExecutor ssh,
                                SshReadGate gate,
                                SystemConfigService config,
                                com.aiops.alert.AlertEngine alertEngine,
                                AuditQueryService audit) {
        this.hostRepo = hostRepo;
        this.metricRepo = metricRepo;
        this.hostService = hostService;
        this.ssh = ssh;
        this.gate = gate;
        this.config = config;
        this.alertEngine = alertEngine;
        this.audit = audit;
        this.pool = HostPollScheduler.workers("metric-collect", gate.metricParallelism());
        this.scheduler = new HostPollScheduler("metric-collect", pool, lastAttempt,
            (id, interval) -> collect(id, interval, null));
    }

    /** 按主机设置需要应用上下文；单测构造路径不装配时退回默认设置。 */
    @Autowired(required = false)
    public void setSettings(MetricSettingsService settings) {
        this.settings = settings;
    }

    @PreDestroy
    void shutdown() {
        scheduler.close();
    }

    /** 仅同步主机和开关。采样由独立的到期队列推进，不等待这一轮任务结束。 */
    @Scheduled(fixedDelay = 10_000, initialDelay = 60_000)
    public void refreshSchedule() {
        try {
            if (!enabled()) {
                scheduler.refresh(Map.of(), 0);
                return;
            }
            Set<Long> ids = hostRepo.pollableHostIds();
            var snapshot = settings == null ? Map.<Long, MetricSettingsService.Settings>of() : settings.getAll(ids);
            Map<Long, Long> periods = new LinkedHashMap<>();
            for (Long id : ids) {
                var policy = snapshot.getOrDefault(id, defaultSettings());
                if (policy.enabled()) periods.put(id, policy.intervalSeconds() * 1000L);
            }
            lastAttempt.keySet().retainAll(ids);
            scheduler.refresh(periods, startupSpreadMs);
        } catch (RuntimeException failure) {
            // 设置或资产快照读取失败时不再按过期配置继续连接。
            scheduler.refresh(Map.of(), 0);
            throw failure;
        }
    }

    /** 显式触发一次同步采集，遵守全局开关。 */
    public void tick() {
        if (enabled()) collectAll();
    }

    /** 与采样节拍分离；每台每次最多清理一批，留出短事务给采样写入。 */
    @Scheduled(fixedDelay = 60_000, initialDelay = 90_000)
    public void cleanupExpired() {
        List<Host> hosts = hostRepo.findAll();
        if (settings != null) settings.pruneOrphans(hostRepo::currentHostIds);
        var retention = settings == null ? Map.<Long, Integer>of()
            : settings.retentionForCleanup(hosts.stream().map(Host::getId).toList());
        Instant now = Instant.now();
        int removed = 0;
        for (Host h : hosts) {
            try {
                int days = settings == null ? RETENTION_DAYS
                    : retention.getOrDefault(h.getId(), MetricSettingsService.MAX_RETENTION_DAYS);
                removed += metricRepo.deleteByHostIdOlderThanBatch(h.getId(),
                    now.minus(Duration.ofDays(days)));
            } catch (RuntimeException e) {
                log.warn("主机 {} 的监控历史清理失败：{}", h.getId(), e.getMessage());
            }
        }
        try {
            removed += metricRepo.deleteOlderThanBatch(
                now.minus(Duration.ofDays(MetricSettingsService.MAX_RETENTION_DAYS)));
        } catch (RuntimeException e) {
            log.warn("监控历史兜底清理失败：{}", e.getMessage());
        }
        if (removed > 0) log.info("指标保留期清理：删除 {} 条采样", removed);
    }

    public boolean enabled() {
        String v = config.get(KEY_METRIC_ENABLED);
        return v == null || v.isBlank() || "true".equalsIgnoreCase(v.trim());
    }

    private MetricSettingsService.Settings settingsOf(Long hostId) {
        return settings == null ? defaultSettings() : settings.get(hostId);
    }

    private static MetricSettingsService.Settings defaultSettings() {
        return new MetricSettingsService.Settings(true, RETENTION_DAYS, 10,
            MetricSettingsService.ALL, MetricSettingsService.ALL);
    }

    private boolean due(Long id, long intervalMs) {
        Instant last = lastAttempt.get(id);
        return last == null || !last.plusMillis(intervalMs).isAfter(Instant.now());
    }

    /** 同步采集所有到期主机，沿用整轮 90 秒上限。 */
    public int collectAll() {
        List<Host> hosts = hostRepo.findAll();
        var snapshot = settings == null ? Map.<Long, MetricSettingsService.Settings>of()
            : settings.getAll(hosts.stream().map(Host::getId).toList());
        List<Host> ready = new ArrayList<>();
        Map<Long, Long> periods = new LinkedHashMap<>();
        for (Host h : hosts) {
            var policy = snapshot.get(h.getId());
            if (policy == null) policy = settingsOf(h.getId());
            long period = policy.intervalSeconds() * 1000L;
            if (policy.enabled() && due(h.getId(), period)) {
                ready.add(h);
                periods.put(h.getId(), period);
            }
        }
        return scheduler.runOnce(ready, Duration.ofSeconds(90),
            h -> collect(h.getId(), periods.get(h.getId()), h) == Outcome.SUCCESS);
    }

    /** 立即采一台（详情页「刷新」按钮），返回本次采样；离线或解析失败返回 null。 */
    public HostMetric collectNow(Long hostId, String operator) {
        Host h = hostService.require(hostId);
        h.requireFingerprint();
        /*
         * 许可在 try 之外获取：同主机已有读取任务时直接抛 429，
         * 不能进到下面的 finally 被当成一次「没采到数据」并写审计。
         */
        try (SshReadGate.Permit permit = gate.acquire(hostId)) {
            LeaseHandle lease = reserveHost(hostId);
            if (leases != null && lease == null) throw new com.aiops.common.BizException(429, "这台主机正在采集指标，请稍后重试");
            long started = System.nanoTime();
            HostMetric saved = null;
            try {
                if (lease != null) leases.recordMetricAttempt(lease, hostId, Duration.ZERO, true);
                saved = attempt(h, lease);
                return saved;
            } finally {
                if (lease != null) leases.releaseWork(lease);
                auditManualCollect(h, operator, saved != null, elapsedMs(started));
            }
        }
    }

    /**
     * 手动采集的最小元数据审计：操作者/主机/固定类别/结果/耗时。
     *
     * <p>操作者由已认证入口传入，团队成员不一定是主机创建人。
     * 内部调用没有操作者时记 system；不记录采集输出或口令。
     */
    private void auditManualCollect(Host h, String operator, boolean ok, long durationMs) {
        try {
            String actor = operator == null || operator.isBlank() ? "system" : operator;
            audit.recordForHost(h, actor, AUDIT_KIND_COLLECT, CommandAudit.SOURCE_HOSTINFO,
                ok, ok ? null : "未采集到指标", null, null, null, durationMs);
        } catch (RuntimeException ignored) {
            // 审计失败不能把一次采集结果变成 500。
        }
    }

    private static long elapsedMs(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000;
    }

    /** 先占用本机读取额度，再按最新资产和集群租约复核。只有实际尝试才开始计时。 */
    private Outcome collect(Long id, long intervalMs, Host snapshot) {
        try (var permit = snapshot == null ? gate.acquireBackground(id) : gate.tryAcquire(id)) {
            if (permit == null) return Outcome.BUSY;
            // 排队期间可能有人已经手动刷新过。
            if (!due(id, intervalMs)) return Outcome.DEFERRED;
            Host host = snapshot != null ? snapshot : hostRepo.findById(id).orElse(null);
            if (host == null || !host.hasFingerprint() || Thread.currentThread().isInterrupted()) return Outcome.DEFERRED;
            LeaseHandle lease = reserveHost(id);
            if (leases != null && lease == null) return Outcome.DEFERRED;
            try {
                if (lease != null && !leases.recordMetricAttempt(lease, id,
                        Duration.ofMillis(intervalMs), false)) return Outcome.DEFERRED;
                return attempt(host, lease) == null ? Outcome.FAILED : Outcome.SUCCESS;
            } finally {
                if (lease != null) leases.releaseWork(lease);
            }
        } catch (RuntimeException e) {
            log.debug("主机 {} 指标采集失败：{}", id, e.getClass().getSimpleName());
            return Outcome.FAILED;
        }
    }

    private LeaseHandle reserveHost(Long hostId) {
        return leases == null ? null : leases.reserveWork("metric:collect:" + hostId).orElse(null);
    }

    private HostMetric attempt(Host h, LeaseHandle lease) {
        lastAttempt.put(h.getId(), Instant.now());
        Sample sample = lease == null ? sample(h) : leases.runWhileOwned(lease, () -> sample(h));
        return sample == null ? null : save(h, sample, lease);
    }

    private Sample sample(Host h) {
        String password = hostService.decryptPassword(h);
        if (password == null) {
            return null;
        }
        SshExecutor.SshExecResult r = ssh.exec(h, password, COLLECT_COMMAND, 30);
        if (r == null || !r.isSuccess() || r.stdout() == null) {
            return null;
        }
        Sample sample = parse(r.stdout());
        return sample.hasMeasurements() ? sample : null;
    }

    private HostMetric save(Host h, Sample s, LeaseHandle lease) {
        HostMetric m = new HostMetric();
        m.setHostId(h.getId());
        m.setCollectedAt(Instant.now());
        m.setCpuPct(s.cpuPct());
        m.setMemPct(s.memPct());
        m.setDiskPct(s.diskPct());
        m.setLoad1(s.load1());
        m.setNetRxBytes(s.netRxBytes());
        m.setNetTxBytes(s.netTxBytes());
        m.setLoad5(s.load5());
        m.setLoad15(s.load15());
        m.setMemTotalBytes(s.memTotalBytes());
        m.setMemUsedBytes(s.memUsedBytes());
        m.setMemAvailableBytes(s.memAvailableBytes());
        m.setSwapTotalBytes(s.swapTotalBytes());
        m.setSwapUsedBytes(s.swapUsedBytes());
        m.setDiskTotalBytes(s.diskTotalBytes());
        m.setDiskUsedBytes(s.diskUsedBytes());
        m.setCpuModel(s.cpuModel());
        m.setCpuCores(s.cpuCores());
        if (s.diskTotals() != null) {
            m.setDiskReadBytes(s.diskTotals()[0]);
            m.setDiskWriteBytes(s.diskTotals()[1]);
            m.setDiskReads(s.diskTotals()[2]);
            m.setDiskWrites(s.diskTotals()[3]);
        }
        m.setNetJson(MetricSnapshots.netJson(s.net()));
        m.setDiskJson(MetricSnapshots.diskJson(s.disk()));
        HostMetric saved = lease == null ? metricRepo.save(m) : leases.commitWhileOwned(lease, () -> metricRepo.save(m));
        // 落库之后立刻判定：告警看到的是"这一条已经存下来的数据"，
        // 连续性回查也就包括了本次采样。
        try {
            alertEngine.evaluate(h, saved);
        } catch (RuntimeException e) {
            log.warn("主机「{}」告警判定失败：{}", h.getName(), e.getMessage());
        }
        return saved;
    }

    // ------------------------------------------------------------------
    // 解析：与采集解耦，单测可以直接喂字符串
    // ------------------------------------------------------------------

    /** 一次采样的解析结果；任何一项取不到就是 null，不让整条记录失败。 */
    public record Sample(Double cpuPct, Double memPct, Double diskPct, Double load1,
                         Long netRxBytes, Long netTxBytes,
                         Double load5, Double load15,
                         Long memTotalBytes, Long memUsedBytes, Long memAvailableBytes,
                         Long swapTotalBytes, Long swapUsedBytes,
                         Long diskTotalBytes, Long diskUsedBytes,
                         String cpuModel, Integer cpuCores,
                         Map<String, long[]> net, Map<String, long[]> disk,
                         long[] diskTotals) {
        // CPU 型号和核数是静态信息，不能单独证明本轮采到了指标。
        boolean hasMeasurements() {
            return cpuPct != null || memPct != null || diskPct != null
                || load1 != null || load5 != null || load15 != null
                || memTotalBytes != null || diskTotalBytes != null
                || netRxBytes != null || !net.isEmpty() || !disk.isEmpty();
        }
    }

    /** 把命令输出按 @@SECTION 切成段落。 */
    static Map<String, List<String>> sections(String stdout) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        String cur = null;
        for (String raw : stdout.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("@@")) {
                cur = line.substring(2);
                out.put(cur, new ArrayList<>());
            } else if (cur != null && !line.isEmpty()) {
                out.get(cur).add(line);
            }
        }
        return out;
    }

    public static Sample parse(String stdout) {
        Map<String, List<String>> sec = sections(stdout);
        Double cpu = cpuPct(first(sec, "CPU1"), first(sec, "CPU2"));
        List<String> memLines = sec.getOrDefault("MEM", List.of());
        Double mem = memPct(memLines);
        Double disk = diskPct(first(sec, "DISK"));
        String loadLine = first(sec, "LOAD");
        Double load = load1(loadLine);
        var network = MetricDeviceParsers.network(sec.getOrDefault("NET", List.of()));
        long[] net = network.totals();
        long[] memB = memBytes(memLines);
        long[] diskB = dfBytes(first(sec, "DISKB"));
        String model = first(sec, "CPUMODEL");

        List<String> whole = MetricDeviceParsers.wholeDisks(
            sec.getOrDefault("BLOCKS", List.of()));
        Map<String, long[]> diskDevices = whole.isEmpty()
            ? Map.of()
            : MetricDeviceParsers.diskCounters(sec.getOrDefault("DISKSTATS", List.of()), whole);
        long[] diskTotals = diskDevices.isEmpty()
            ? null : MetricDeviceParsers.diskTotals(diskDevices);

        return new Sample(cpu, mem, disk, load,
            net == null ? null : net[0], net == null ? null : net[1],
            loadN(loadLine, 1), loadN(loadLine, 2),
            memB == null ? null : memB[0], memB == null ? null : memB[1],
            memB == null ? null : memB[2], memB == null ? null : memB[3],
            memB == null ? null : memB[4],
            diskB == null ? null : diskB[0], diskB == null ? null : diskB[1],
            model == null ? null : model.trim(),
            intOf(first(sec, "CPUCORES")),
            network.devices(), diskDevices, diskTotals);
    }

    private static String first(Map<String, List<String>> sec, String key) {
        List<String> v = sec.get(key);
        return v == null || v.isEmpty() ? null : v.get(0);
    }

    /**
     * 两次 /proc/stat 首行作差算瞬时 CPU。
     * 字段：cpu user nice system idle iowait irq softirq steal guest guest_nice。
     *
     * <p>guest / guest_nice 已经包含在 user / nice 里，重复累加会虚增总量；
     * 这里只累计前 8 个字段，并兼容字段数差异与计数回退。
     */
    static Double cpuPct(String first, String second) {
        if (first == null || second == null) {
            return null;
        }
        long[] a = cpuFields(first);
        long[] b = cpuFields(second);
        if (a == null || b == null) {
            return null;
        }
        int fields = Math.min(8, Math.min(a.length, b.length));
        if (fields < 5) {
            return null;
        }
        long totalDelta = 0;
        for (int i = 0; i < fields; i++) {
            long delta = b[i] - a[i];
            if (delta < 0) {
                // 计数器回退（重启/溢出）时这一对样本不可用，返回 null 而不是算出负值。
                return null;
            }
            totalDelta += delta;
        }
        if (totalDelta <= 0) {
            return null;
        }
        // idle 与 iowait 都算"没干活"
        long idleDelta = (b[3] - a[3]) + (b[4] - a[4]);
        return clamp100(100.0 * (totalDelta - idleDelta) / totalDelta);
    }

    private static long[] cpuFields(String line) {
        String[] p = line.trim().split("\\s+");
        if (p.length < 6 || !"cpu".equals(p[0])) {
            return null;
        }
        long[] v = new long[p.length - 1];
        try {
            for (int i = 1; i < p.length; i++) {
                v[i - 1] = Long.parseLong(p[i]);
            }
        } catch (NumberFormatException e) {
            return null;
        }
        return v;
    }

    /** MemTotal / MemAvailable（kB）；用 available 而不是 free，buff/cache 不算真占用。 */
    static Double memPct(List<String> lines) {
        Long total = null;
        Long avail = null;
        for (String line : lines) {
            String[] p = line.split(":");
            if (p.length < 2) {
                continue;
            }
            String value = p[1].trim().split("\\s+")[0];
            try {
                if ("MemTotal".equals(p[0].trim())) {
                    total = Long.parseLong(value);
                } else if ("MemAvailable".equals(p[0].trim())) {
                    avail = Long.parseLong(value);
                }
            } catch (NumberFormatException ignored) {
                // 某些精简系统会缺字段，缺一项就整体算不出来
            }
        }
        if (total == null || total <= 0 || avail == null) {
            return null;
        }
        return clamp100(100.0 * (total - avail) / total);
    }

    /** df -P 末列形如 "/dev/sda1 41152736 123 26700000 32% /"。 */
    static Double diskPct(String line) {
        if (line == null || line.isBlank()) {
            return null;
        }
        for (String token : line.trim().split("\\s+")) {
            if (token.endsWith("%")) {
                try {
                    return clamp100(Double.parseDouble(token.substring(0, token.length() - 1)));
                } catch (NumberFormatException e) {
                    return null;
                }
            }
        }
        return null;
    }

    static Double load1(String line) {
        if (line == null || line.isBlank()) {
            return null;
        }
        try {
            return Double.parseDouble(line.trim().split("\\s+")[0]);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** /proc/loadavg 的前三个值是 1 / 5 / 15 分钟平均负载，按序号取。 */
    static Double loadN(String line, int index) {
        if (line == null || line.isBlank()) {
            return null;
        }
        String[] p = line.trim().split("\\s+");
        if (p.length <= index) {
            return null;
        }
        try {
            return Double.parseDouble(p[index]);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static Integer intOf(String s) {
        try {
            return s == null || s.isBlank() ? null : Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * /proc/meminfo 的 MemTotal / MemAvailable / SwapTotal / SwapFree（kB）换算成字节。
     * 返回 {总量, 已用, 可用, Swap 总量, Swap 已用}；缺 MemTotal 就整体算不出来。
     */
    static long[] memBytes(List<String> lines) {
        Long total = null;
        Long avail = null;
        Long swapTotal = null;
        Long swapFree = null;
        for (String line : lines) {
            String[] p = line.split(":");
            if (p.length < 2) {
                continue;
            }
            String key = p[0].trim();
            String value = p[1].trim().split("\\s+")[0];
            try {
                long kb = Long.parseLong(value);
                switch (key) {
                    case "MemTotal" -> total = kb;
                    case "MemAvailable" -> avail = kb;
                    case "SwapTotal" -> swapTotal = kb;
                    case "SwapFree" -> swapFree = kb;
                    default -> { /* 别的行不关心 */ }
                }
            } catch (NumberFormatException ignored) {
                // 缺一项就只用已有的，不整体作废
            }
        }
        if (total == null) {
            return null;
        }
        long usedKb = avail == null ? total : Math.max(0, total - avail);
        long swapKb = swapTotal == null ? 0 : swapTotal;
        long swapUsedKb = swapFree == null ? 0 : Math.max(0, swapKb - swapFree);
        return new long[]{total * 1024, usedKb * 1024,
            (avail == null ? 0 : avail) * 1024, swapKb * 1024, swapUsedKb * 1024};
    }

    /** df -P -B1 的一行：文件系统 总量 已用 可用 百分比 挂载点，单位字节。 */
    static long[] dfBytes(String line) {
        if (line == null || line.isBlank()) {
            return null;
        }
        String[] p = line.trim().split("\\s+");
        if (p.length < 4) {
            return null;
        }
        try {
            return new long[]{Long.parseLong(p[1]), Long.parseLong(p[2])};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static long[] netBytes(List<String> lines) {
        return MetricDeviceParsers.network(lines).totals();
    }

    private static Double clamp100(double v) {
        if (v < 0) {
            return 0.0;
        }
        return v > 100 ? 100.0 : Math.round(v * 100) / 100.0;
    }
}
