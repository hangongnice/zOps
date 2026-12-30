package com.aiops.alert;

import com.aiops.host.Host;
import com.aiops.metric.HostMetric;
import com.aiops.repo.AlertRepositories;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.MetricRepositories;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 告警判定引擎：每轮指标落库后调用一次。
 *
 * <p>三条准则，都是为了避免"告警把人吵聋"：
 * <ol>
 *   <li><b>连续 N 次才触发</b>：一次抖动不算问题。N 由规则的 durationCount 决定，
 *       判定时回查最近 N 条采样，全部越线才成立。</li>
 *   <li><b>同规则同主机只保留一条未处理记录</b>：持续越线只累加次数与刷新时间，
 *       不每分钟新建一条。</li>
 *   <li><b>值恢复即关闭</b>：不需要人手工"解决"，因为指标本身已经说明问题过去了；
 *       人只需要处理"为什么高过"这件事。</li>
 * </ol>
 */
@Service
public class AlertEngine {
    private static final Logger log = LoggerFactory.getLogger(AlertEngine.class);
    /**
     * 连续采样允许的最大相邻间隔。采集周期默认 1 分钟，5 分钟窗口既容忍抖动，
     * 又不会把“相隔一天的三条高值”误判成连续三次。
     */
    static final Duration MAX_SAMPLE_GAP = Duration.ofMinutes(5);
    // User-created rules have positive auto-increment IDs.
    private static final long REACHABILITY_RULE = 0L;
    private static final int FAILED_PROBES = 3;

    private final AlertRepositories.AlertRuleRepo ruleRepo;
    private final AlertRepositories.OpsAlertRepo alertRepo;
    private final MetricRepositories.HostMetricRepo metricRepo;
    private final HostRepositories.HostRepo hostRepo;
    @org.springframework.beans.factory.annotation.Autowired
    private com.aiops.host.HostService hosts;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.repo.UserRepositories.UserRepo users;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.config.SystemConfigService config;

    @org.springframework.beans.factory.annotation.Autowired
    private AlertPushService gatewayPush;
    private final AlertNotifier notifier;
    private final com.aiops.metric.MetricSettingsService metricSettings;

    public AlertEngine(AlertRepositories.AlertRuleRepo ruleRepo,
                       AlertRepositories.OpsAlertRepo alertRepo,
                       MetricRepositories.HostMetricRepo metricRepo,
                       HostRepositories.HostRepo hostRepo,
                       AlertNotifier notifier) {
        this(ruleRepo, alertRepo, metricRepo, hostRepo, notifier, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public AlertEngine(AlertRepositories.AlertRuleRepo ruleRepo,
                       AlertRepositories.OpsAlertRepo alertRepo,
                       MetricRepositories.HostMetricRepo metricRepo,
                       HostRepositories.HostRepo hostRepo,
                       AlertNotifier notifier, com.aiops.metric.MetricSettingsService metricSettings) {
        this.ruleRepo = ruleRepo;
        this.alertRepo = alertRepo;
        this.metricRepo = metricRepo;
        this.hostRepo = hostRepo;
        this.notifier = notifier;
        this.metricSettings = metricSettings;
    }

    /** 对一台主机的最新采样跑一遍全部启用规则。 */
    @Transactional
    public void evaluate(Host host, HostMetric metric) {
        if (host == null || metric == null) {
            return;
        }
        // 同主机串行判定：后台采集与手动采集可能同时进入这里。
        // 行锁在事务提交时释放，后到的事务能看到先到者创建的告警。
        Host currentHost = host;
        if (hostRepo != null) {
            currentHost = hostRepo.lockById(host.getId()).orElse(null);
            if (currentHost == null) return;
        }
        List<AlertRule> rules = ruleRepo.findByEnabledOrderByIdAsc(1);
        for (AlertRule rule : rules) {
            try {
                if (!rule.coversHost(currentHost)) {
                    continue;
                }
                if (rule.personalRule() && hosts != null) {
                    try { hosts.assertCanManageHost(currentHost, rule.getCreatedBy()); }
                    catch (com.aiops.common.BizException denied) { continue; }
                }
                Double value = valueOf(rule.getMetric(), metric);
                if (value == null) {
                    continue;
                }
                if (breached(rule, value)) {
                    if (confirmed(rule, currentHost.getId())) {
                        fire(rule, currentHost, value);
                    }
                } else {
                    Long resolved = resolve(rule.getId(), currentHost.getId());
                    Host recovered = currentHost;
                    if (resolved != null) afterCommit(() -> notifier.deliverScoped(
                        "指标已恢复 · " + recovered.getName(), "规则「" + rule.getName() + "」已恢复正常。",
                        recovered.getId(), rule.personalRule() ? rule.getCreatedBy() : recovered.getCreatedBy(),
                        recovered.getTeamId(), rule.personalRule(), resolved));
                }
            } catch (RuntimeException e) {
                // 一条规则算错不该影响其它规则，更不该影响采集
                log.warn("告警规则「{}」判定失败：{}", rule.getName(), e.getMessage());
            }
        }
    }

    /** Called synchronously while recordProbe holds the host row lock. */
    @org.springframework.context.event.EventListener
    public void onProbe(com.aiops.host.HostService.ProbeResult probe) {
        Host host = probe.host();
        int previous = host.probeFailures();
        boolean monitored = metricSettings.get(host.getId()).enabled()
            && switchEnabled(com.aiops.host.HostProbeService.KEY_PROBE_ENABLED)
            && switchEnabled(com.aiops.metric.MetricCollectService.KEY_METRIC_ENABLED);
        int failures = monitored && !probe.online() ? Math.min(previous + 1, FAILED_PROBES) : 0;
        host.recordProbeFailures(failures);
        if (previous == failures || (previous < FAILED_PROBES && failures < FAILED_PROBES)) return;
        AlertRule rule = new AlertRule();
        rule.setId(REACHABILITY_RULE);
        rule.setMetric("ssh_failures");
        rule.setName("SSH 连续探测失败");
        rule.setThreshold((double) FAILED_PROBES);
        rule.setComparator(AlertRule.OP_GE);
        rule.setLevel(AlertRule.LEVEL_CRITICAL);
        if (failures == FAILED_PROBES) {
            fire(rule, host, failures);
            return;
        }
        Long alertId = resolve(REACHABILITY_RULE, host.getId());
        if (monitored) afterCommit(() -> notifier.deliverScoped("SSH 探测已恢复 · " + host.getName(),
            "主机 " + host.getName() + " 已重新通过 SSH 探测。", host.getId(),
            host.getCreatedBy(), host.getTeamId(), false, alertId));
    }

    private boolean switchEnabled(String key) {
        String value = config.get(key);
        return value == null || value.isBlank() || "true".equalsIgnoreCase(value.trim());
    }

    /** 从一次采样里取规则关心的那个值。 */
    static Double valueOf(String metric, HostMetric m) {
        return switch (metric) {
            case AlertRule.METRIC_CPU -> m.getCpuPct();
            case AlertRule.METRIC_MEM -> m.getMemPct();
            case AlertRule.METRIC_DISK -> m.getDiskPct();
            case AlertRule.METRIC_LOAD -> m.getLoad1();
            default -> null;
        };
    }

    static boolean breached(AlertRule rule, double value) {
        double t = rule.getThreshold() == null ? 0 : rule.getThreshold();
        return switch (rule.getComparator()) {
            case AlertRule.OP_GE -> value >= t;
            case AlertRule.OP_LT -> value < t;
            case AlertRule.OP_LE -> value <= t;
            default -> value > t;
        };
    }

    /** 连续 N 条采样都越线才算成立；样本不足 N 条或相邻样本间隔过大都不算。 */
    private boolean confirmed(AlertRule rule, Long hostId) {
        int n = rule.getDurationCount() == null ? 1 : Math.max(1, rule.getDurationCount());
        if (n == 1) {
            return true;
        }
        List<HostMetric> recent = metricRepo.recent(hostId, n);
        if (recent.size() < n) {
            return false;
        }
        // 可配置为 10 分钟采样；固定 5 分钟窗口会让连续确认永远无法成立。
        Duration maxGap = metricSettings == null ? MAX_SAMPLE_GAP : Duration.ofSeconds(
            Math.max(MAX_SAMPLE_GAP.toSeconds(), 2L * metricSettings.get(hostId).intervalSeconds() + 30));
        // recent 按时间倒序：检查每一对相邻样本的真实时间间隔，断档不能拼成连续窗口。
        for (int i = 0; i + 1 < recent.size(); i++) {
            Instant newer = recent.get(i).getCollectedAt();
            Instant older = recent.get(i + 1).getCollectedAt();
            if (newer == null || older == null
                || Duration.between(older, newer).compareTo(maxGap) > 0) {
                return false;
            }
        }
        for (HostMetric m : recent) {
            Double v = valueOf(rule.getMetric(), m);
            if (v == null || !breached(rule, v)) {
                return false;
            }
        }
        return true;
    }

    private void fire(AlertRule rule, Host host, double value) {
        Instant now = Instant.now();
        Optional<OpsAlert> existing = findActive(rule.getId(), host.getId());
        if (existing.isPresent()) {
            OpsAlert a = existing.get();
            a.setValue(round(value));
            a.setLastAt(now);
            a.setFireCount((a.getFireCount() == null ? 1 : a.getFireCount()) + 1);
            alertRepo.save(a);
            return;
        }
        OpsAlert a = new OpsAlert();
        a.setRuleId(rule.getId());
        a.setRuleName(rule.getName());
        a.setHostId(host.getId());
        a.setHostName(host.getName());
        boolean teamMode = config == null || !config.personalMode();
        if (rule.personalRule()) {
            a.setAlertScope(OpsAlert.SCOPE_PERSONAL);
            a.setScopeOwnerId(ownerId(rule.getCreatedBy()));
        } else if (teamMode && host.getTeamId() != null) {
            a.setAlertScope(OpsAlert.SCOPE_TEAM);
            a.setScopeTeamId(host.getTeamId());
        } else {
            a.setAlertScope(OpsAlert.SCOPE_OWNER);
            a.setScopeOwnerId(ownerId(host.getCreatedBy()));
        }
        a.setMetric(rule.getMetric());
        a.setValue(round(value));
        a.setThreshold(rule.getThreshold());
        a.setLevel(rule.getLevel());
        a.setPriority(rule.getPriority());
        a.setComparator(rule.getComparator());
        a.setStatus(OpsAlert.STATUS_OPEN);
        a.setFireCount(1);
        a.setFirstAt(now);
        a.setLastAt(now);
        alertRepo.save(a);
        if (gatewayPush != null) gatewayPush.enqueue(a,host);
        // 只有“确实创建了新的活动告警”才通知，且在事务提交后发送：
        // 回滚时不应留下已经发出的告警消息。
        afterCommit(() -> sendNotification(rule, host, value, a.getId()));
    }

    private void afterCommit(Runnable notify) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    // REQUIRES_NEW：提交后的回调里不能复用已经结束的事务资源。
                    try { notify.run(); }
                    catch (RuntimeException e) { log.warn("告警已提交，通知失败", e); }
                }
            });
        } else {
            notify.run();
        }
    }

    // 配置重置使旧探测失效，不代表旧主机已恢复。
    @org.springframework.context.event.EventListener
    public void onProbeReset(com.aiops.host.HostService.ProbeReset reset) {
        Long alertId = resolve(REACHABILITY_RULE, reset.hostId());
        if (alertId != null) log.info("SSH 配置变更，结束主机 {} 的旧探测告警 {}", reset.hostId(), alertId);
    }

    private Long resolve(Long ruleId, Long hostId) {
        Optional<OpsAlert> existing = findActive(ruleId, hostId);
        if (existing.isEmpty()) {
            return null;
        }
        OpsAlert a = existing.get();
        a.setStatus(OpsAlert.STATUS_RESOLVED);
        a.setResolvedAt(Instant.now());
        alertRepo.save(a);
        return a.getId();
    }

    private Optional<OpsAlert> findActive(Long ruleId, Long hostId) {
        return alertRepo.findFirstByRuleIdAndHostIdAndStatusNotOrderByIdDesc(
            ruleId, hostId, OpsAlert.STATUS_RESOLVED);
    }

    private void sendNotification(AlertRule rule, Host host, double value, Long alertId) {
        String title = "【" + rule.getPriority() + " " + AlertPriority.parse(rule.getPriority()).label() + "】" + host.getName() + " " + rule.getName();
        String content = "主机 " + host.getName() + "（" + host.getHost() + "）"
            + metricText(rule.getMetric()) + " 当前 " + round(value) + "，"
            + AlertPriority.condition(rule.getComparator()) + "阈值 " + rule.getThreshold() + "。";
        try {
            notifier.deliverScoped(title, content, host.getId(),
                rule.personalRule() ? rule.getCreatedBy() : host.getCreatedBy(),
                host.getTeamId(), rule.personalRule(), alertId);
        } catch (RuntimeException e) {
            log.warn("告警站内通知/邮件发送失败（告警已提交，不受影响）：{}", e.getMessage());
        }
    }

    private Long ownerId(String name) {
        if (users == null || name == null) return null;
        return users.findByUsername(name).map(com.aiops.user.SysUser::getId).orElse(null);
    }

    public static String metricText(String metric) {
        return switch (metric) {
            case AlertRule.METRIC_CPU -> "CPU 使用率";
            case AlertRule.METRIC_MEM -> "内存使用率";
            case AlertRule.METRIC_DISK -> "磁盘使用率";
            case AlertRule.METRIC_LOAD -> "1 分钟负载";
            case "ssh_failures" -> "SSH 连续探测失败次数";
            default -> metric;
        };
    }

    private static Double round(double v) {
        return Math.round(v * 100) / 100.0;
    }
}
