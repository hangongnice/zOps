package com.aiops.metric;

import com.aiops.common.BizException;
import com.aiops.config.SysConfig;
import com.aiops.config.SystemConfigService;
import com.aiops.repo.MetricRepositories;
import com.aiops.repo.NoticeRepositories;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 按主机保存监控采集设置。
 *
 * <p>整台主机的设置写成 sys_config 里的一条 JSON，而不是拆成四个键：
 * 拆开写的话，前端一次保存要发四次写，中途失败会留下「间隔改了但保留期没改」的半套配置，
 * 而且并发保存会互相覆盖。一条 JSON 天然是一次原子写。
 *
 * <p>默认值：开启采集、保留 7 天、间隔取 {@code aiops.metric.interval-ms}（向下取到档位），
 * 设备取「所有」——这样升级到本版本后不需要任何人先点保存。
 */
@Service
public class MetricSettingsService {

    /** 一台主机的设置在 sys_config 里的键。 */
    static final String KEY_PREFIX = "ops.metric_host.";
    /** 保留天数范围。 */
    static final int MIN_RETENTION_DAYS = 1;
    static final int MAX_RETENTION_DAYS = 30;
    static final int DEFAULT_RETENTION_DAYS = 7;
    /** 可选采集间隔（秒）。 */
    static final List<Integer> INTERVALS = List.of(10, 30, 60, 300, 600);
    /** 设备筛选取「所有」时的取值。 */
    public static final String ALL = "all";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final SystemConfigService config;
    private final MetricRepositories.HostMetricRepo metricRepo;
    private final NoticeRepositories.SysConfigRepo configRepo;
    /** 未单独设置时的默认间隔：沿用原全局采集间隔配置。 */
    private final int defaultIntervalSeconds;

    public MetricSettingsService(SystemConfigService config,
                                 MetricRepositories.HostMetricRepo metricRepo,
                                 NoticeRepositories.SysConfigRepo configRepo,
                                 @Value("${aiops.metric.interval-ms:10000}") long defaultIntervalMs) {
        this.config = config;
        this.metricRepo = metricRepo;
        this.configRepo = configRepo;
        this.defaultIntervalSeconds = snapInterval((int) Math.max(1, defaultIntervalMs / 1000));
    }

    /** 一台主机的有效设置。 */
    public record Settings(boolean enabled, int retentionDays, int intervalSeconds,
                           String network, String disk) {
    }

    /** 设备选项：网卡与磁盘名列表。 */
    public record Devices(List<String> networks, List<String> disks) {
    }

    /** 设置页要展示的：当前值 + 已采集到的设备 + 可选档位。 */
    public record SettingsView(Settings settings, List<String> networks, List<String> disks,
                               List<Integer> intervals, int minRetentionDays,
                               int maxRetentionDays, boolean canManage) {
    }

    public String keyOf(Long hostId) {
        return KEY_PREFIX + hostId;
    }

    public Settings defaults() {
        return new Settings(true, DEFAULT_RETENTION_DAYS, defaultIntervalSeconds, ALL, ALL);
    }

    /** 读取该主机设置；不存在或内容损坏时返回默认值，不因一条坏配置让采集全停。 */
    public Settings get(Long hostId) {
        return parse(config.get(keyOf(hostId)));
    }

    /** 一次读取配置快照，按请求范围返回有效设置。集群下逐台 get 会反复全表读取。 */
    public Map<Long, Settings> getAll(Collection<Long> hostIds) {
        if (hostIds.isEmpty()) return Map.of();
        Map<String, String> snapshot = config.all();
        // 相同配置只在本次快照内复用，下一次读取仍能立即看到更新。
        Map<String, Settings> parsed = new HashMap<>();
        Map<Long, Settings> result = LinkedHashMap.newLinkedHashMap(hostIds.size());
        for (Long id : hostIds) {
            result.put(id, parsed.computeIfAbsent(snapshot.get(keyOf(id)), this::parse));
        }
        return result;
    }

    Map<Long, Integer> retentionForCleanup(Collection<Long> hostIds) {
        if (hostIds.isEmpty()) return Map.of();
        var snapshot = config.all();
        Map<Long, Integer> result = new LinkedHashMap<>();
        for (Long id : hostIds) {
            String key = keyOf(id);
            result.put(id, snapshot.containsKey(key) ? cleanupDays(snapshot.get(key)) : DEFAULT_RETENTION_DAYS);
        }
        return result;
    }

    // 采集可降级到默认设置，删除历史时无法确认保留期则仅执行全局上限。
    private static int cleanupDays(String raw) {
        if (raw == null || raw.isBlank()) return MAX_RETENTION_DAYS;
        try {
            JsonNode days = MAPPER.readTree(raw).path("retentionDays");
            if (days.isIntegralNumber() && days.canConvertToInt()) {
                int value = days.asInt();
                if (value >= MIN_RETENTION_DAYS && value <= MAX_RETENTION_DAYS) return value;
            }
        } catch (tools.jackson.core.JacksonException ignored) {
            return MAX_RETENTION_DAYS;
        }
        return MAX_RETENTION_DAYS;
    }

    private Settings parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return defaults();
        }
        try {
            JsonNode root = MAPPER.readTree(raw);
            if (root == null || !root.isObject()) {
                return defaults();
            }
            boolean enabled = root.path("enabled").isMissingNode()
                || root.path("enabled").asBoolean(true);
            int retention = clampRetention(root.path("retentionDays").asInt(DEFAULT_RETENTION_DAYS));
            int interval = snapInterval(root.path("intervalSeconds").asInt(defaultIntervalSeconds));
            String network = text(root.path("network"));
            String disk = text(root.path("disk"));
            return new Settings(enabled, retention, interval,
                network == null ? ALL : network, disk == null ? ALL : disk);
        } catch (RuntimeException e) {
            return defaults();
        }
    }

    /** 设置页数据：设备清单来自该主机最近一次采样，没采过就是空列表，不额外连 SSH。 */
    public SettingsView view(Long hostId) {
        Devices devices = devicesOf(hostId);
        return new SettingsView(get(hostId), devices.networks(), devices.disks(),
            INTERVALS, MIN_RETENTION_DAYS, MAX_RETENTION_DAYS, false);
    }

    /**
     * 保存并返回生效值。
     *
     * <p>所有字段都在这里校验：间隔只接受固定档位，保留期 1~30 天，
     * 设备必须为空 / all / 该主机真实采集到的名字。未知设备直接拒绝——
     * 否则前端会拿到一个永远画不出数据的筛选器，看起来像采集坏了。
     */
    public Settings save(Long hostId, Settings incoming) {
        if (incoming == null) {
            throw new BizException(400, "监控设置不能为空");
        }
        checkRetention(incoming.retentionDays());
        if (!INTERVALS.contains(incoming.intervalSeconds())) {
            throw new BizException(400, "采集间隔只能是 " + INTERVALS + " 秒");
        }
        Devices devices = devicesOf(hostId);
        String network = normalizeDevice(incoming.network(), devices.networks(), "网卡");
        String disk = normalizeDevice(incoming.disk(), devices.disks(), "磁盘");

        Settings saved = new Settings(incoming.enabled(), incoming.retentionDays(),
            incoming.intervalSeconds(), network, disk);
        config.set(keyOf(hostId), toJson(saved));
        return saved;
    }

    private static void checkRetention(int days) {
        if (days < MIN_RETENTION_DAYS || days > MAX_RETENTION_DAYS) {
            throw new BizException(400, "保留天数只能是 " + MIN_RETENTION_DAYS + "~"
                + MAX_RETENTION_DAYS + " 天");
        }
    }

    private static String normalizeDevice(String value, List<String> existing, String label) {
        String v = value == null ? "" : value.trim();
        if (v.isEmpty() || ALL.equalsIgnoreCase(v)) {
            return ALL;
        }
        if (!existing.contains(v)) {
            throw new BizException(400, "没有采集到这块" + label + "：" + v);
        }
        return v;
    }

    private static String toJson(Settings s) {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("enabled", s.enabled());
        root.put("retentionDays", s.retentionDays());
        root.put("intervalSeconds", s.intervalSeconds());
        root.put("network", s.network());
        root.put("disk", s.disk());
        return MAPPER.writeValueAsString(root);
    }

    /**
     * 清掉已不存在主机的设置键：运行时没有宿主机的设置留在 sys_config 里只会越积越多。
     *
     * <p>两件事必须同时做对：
     * <ul>
     *   <li>先确认这台主机真的不存在（查库），不能用一份可能过时的存活快照 ——
     *       刚建好的主机不能因为快照旧就被删掉设置；</li>
     *   <li>删库里的行之后要让配置缓存失效，否则 {@link SystemConfigService} 里
     *       还留着旧值，删了等于没删。这里先经 {@code config.set} 写空值
     *       （这一步会让缓存失效并把值置成空），再删掉那一行。</li>
     * </ul>
     *
     * <p>只在后台清理任务里调用，失败不影响采集。
     */
    void pruneOrphans(java.util.function.Supplier<java.util.Set<Long>> currentHostIds) {
        try {
            var configs = configRepo.findByKeyStartingWith(KEY_PREFIX);
            if (configs.isEmpty()) return;
            // 先读配置，再查当前主机 ID，不能复用本轮开始时的旧快照。
            var live = currentHostIds.get();
            for (SysConfig c : configs) {
                String key = c.getKey();
                if (key == null || !key.startsWith(KEY_PREFIX)) {
                    continue;
                }
                Long id = parseHostId(key.substring(KEY_PREFIX.length()));
                if (id == null) {
                    configRepo.deleteById(key);
                    continue;
                }
                if (live.contains(id)) {
                    continue;
                }
                // 先写空值让缓存失效（值为空时读取会退回默认值），再删行
                config.set(key, "");
                configRepo.deleteById(key);
            }
        } catch (RuntimeException e) {
            // 清理失败不能影响本轮采集
        }
    }

    private static Long parseHostId(String raw) {
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 最近一次采样里的设备名；没有采样时为空。 */
    public Devices devicesOf(Long hostId) {
        Optional<HostMetric> latest = metricRepo.findFirstByHostIdOrderByCollectedAtDesc(hostId);
        if (latest.isEmpty()) {
            return new Devices(List.of(), List.of());
        }
        HostMetric m = latest.get();
        return new Devices(
            List.copyOf(MetricSnapshots.parseNet(m.getNetJson()).keySet()),
            List.copyOf(MetricSnapshots.parseDisk(m.getDiskJson()).keySet()));
    }

    private static int clampRetention(int v) {
        return Math.max(MIN_RETENTION_DAYS, Math.min(MAX_RETENTION_DAYS, v));
    }

    /** 非档位值向下取到最近档位；低于 10 取 10。 */
    static int snapInterval(int seconds) {
        int out = INTERVALS.get(0);
        for (int candidate : INTERVALS) {
            if (candidate <= seconds) {
                out = candidate;
            }
        }
        return out;
    }

    private static String text(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        String v = node.asText("");
        return v == null || v.isBlank() ? null : v.trim();
    }
}
