package com.aiops.alert;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.aiops.host.Host;
import com.aiops.metric.HostMetric;
import com.aiops.notice.AppNotice;
import com.aiops.repo.AlertRepositories;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.MetricRepositories;
import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 告警事务与通知的真实回归（H2，但走完整 Spring 事务与 afterCommit）。
 *
 * <p>重点不是 mock 调用次数，而是：
 * <ul>
 *   <li>告警事务提交后，站内通知确实落到另一个事务里；</li>
 *   <li>告警事务回滚时，没有任何通知；</li>
 *   <li>同主机同规则并发判定只产生一条活动告警，并且只通知一轮。</li>
 * </ul>
 */
@SpringBootTest
@ActiveProfiles("test")
class AlertEngineTransactionIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired AlertEngine engine;
    @Autowired AlertRuleController ruleController;
    @Autowired com.aiops.host.HostService hostService;
    @Autowired AlertRepositories.AlertRuleRepo rules;
    @Autowired AlertRepositories.OpsAlertRepo alerts;
    @Autowired HostRepositories.HostRepo hosts;
    @Autowired MetricRepositories.HostMetricRepo metrics;
    @Autowired UserRepositories.UserRepo users;
    @Autowired NoticeRepositories.NoticeRepo notices;
    @Autowired PlatformTransactionManager txManager;

    private SysUser admin;
    private SysUser owner;
    private Host host;
    private AlertRule rule;
    private HostMetric metric;

    @BeforeEach
    void setUp() {
        int n = SEQ.incrementAndGet();
        admin = user("alert_admin_" + n, SysUser.ROLE_ADMIN);
        owner = user("alert_owner_" + n, SysUser.ROLE_USER);

        host = new Host();
        host.setHostKeyFp("SHA256:" + "A".repeat(43));
        host.setName("alert-host-" + n);
        host.setHost("10.20.30." + (n % 200 + 1));
        host.setPort(22);
        host.setUsername("root");
        host.setPasswordEnc("test-enc");
        host.setCreatedBy(owner.getUsername());
        host = hosts.saveAndFlush(host);

        // 老规则的 scope=all 会干扰本用例，先全部停用；只保留针对本主机的一条。
        for (AlertRule other : rules.findAll()) {
            if (!Integer.valueOf(0).equals(other.getEnabled())) {
                other.setEnabled(0);
                rules.save(other);
            }
        }
        rule = new AlertRule();
        rule.setName("并发规则-" + n);
        rule.setMetric(AlertRule.METRIC_CPU);
        rule.setComparator(AlertRule.OP_GT);
        rule.setThreshold(50.0);
        rule.setDurationCount(1);
        rule.setLevel(AlertRule.LEVEL_WARNING);
        rule.setScope(AlertRule.SCOPE_HOSTS);
        rule.setTargetIds(String.valueOf(host.getId()));
        rule.setEnabled(1);
        rule = rules.saveAndFlush(rule);

        metric = new HostMetric();
        metric.setHostId(host.getId());
        metric.setCollectedAt(Instant.now());
        metric.setCpuPct(95.0);
        metric.setMemPct(40.0);
        metric.setDiskPct(30.0);
        metric.setLoad1(1.0);
        metric = metrics.saveAndFlush(metric);
    }

    @ParameterizedTest
    @ValueSource(doubles = {50.01, 95.0, 100.0})
    @DisplayName("提交后：活动告警落库且站内通知在独立事务中写入")
    void commitCreatesAlertAndNotification(double cpu) {
        metric.setCpuPct(cpu);
        long before = alertNotices();

        transaction().executeWithoutResult(status -> engine.evaluate(host, metric));

        assertEquals(1, alerts.countByHostIdAndStatusNot(host.getId(), OpsAlert.STATUS_RESOLVED));
        assertEquals(before + 1, alertNotices(), "提交后应恰好产生一条站内通知");
        List<OpsAlert> active = alerts.findByHostIdOrderByLastAtDesc(host.getId(),
            PageRequest.of(0, 10));
        assertEquals(1, active.get(0).getFireCount());
    }

    @ParameterizedTest
    @ValueSource(doubles = {50.01, 95.0, 100.0})
    @DisplayName("回滚后：没有活动告警，也没有任何通知")
    void rollbackLeavesNoAlertAndNoNotification(double cpu) {
        metric.setCpuPct(cpu);
        long before = alertNotices();

        try {
            transaction().executeWithoutResult(status -> {
                engine.evaluate(host, metric);
                throw new IllegalStateException("模拟事务回滚");
            });
        } catch (IllegalStateException expected) {
            // 预期异常。
        }

        assertEquals(0, alerts.countByHostIdAndStatusNot(host.getId(), OpsAlert.STATUS_RESOLVED));
        assertEquals(before, alertNotices(), "回滚事务不得留下告警通知");
    }

    @Test
    @DisplayName("并发判定：同主机同规则只一条活动告警，只通知一轮")
    void concurrentEvaluationCreatesSingleActiveAlertAndOneNotification() throws Exception {
        long before = alertNotices();
        int workers = 4;
        CountDownLatch start = new CountDownLatch(1);
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        Thread[] threads = new Thread[workers];
        for (int i = 0; i < workers; i++) {
            threads[i] = new Thread(() -> {
                try {
                    start.await();
                    engine.evaluate(host, metric);
                } catch (Throwable t) {
                    errors.add(t);
                }
            }, "alert-eval-" + i);
            threads[i].start();
        }
        start.countDown();
        for (Thread t : threads) {
            t.join();
        }

        assertTrue(errors.isEmpty(), "并发判定不应抛异常：" + errors);
        assertEquals(1, alerts.countByHostIdAndStatusNot(host.getId(), OpsAlert.STATUS_RESOLVED),
            "同一规则同一主机只能有一条活动告警");
        assertEquals(before + 1, alertNotices(), "只有首次创建告警才允许通知一轮");
    }

    private TransactionTemplate transaction() {
        return new TransactionTemplate(txManager);
    }

    @Test void changingMetricKeepsCpuHistoryAndNotifiesForMemory() {
        engine.evaluate(host, metric);
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setAttribute(com.aiops.security.AuthInterceptor.ATTR_USERNAME, admin.getUsername());
        var form = new AlertRuleController.RuleRequest();
        form.setName("内存告警"); form.setMetric("mem"); form.setThreshold(30.0);
        form.setScope("hosts"); form.setTargetIds(host.getId().toString());
        long previous = alertNotices();
        ruleController.update(rule.getId(), form, request);
        engine.evaluate(host, metric);
        var records = alerts.findByHostIdOrderByLastAtDesc(host.getId(), PageRequest.of(0, 10));
        assertEquals(2, records.size());
        assertTrue(records.stream().anyMatch(a -> "cpu".equals(a.getMetric()) && "resolved".equals(a.getStatus())));
        assertTrue(records.stream().anyMatch(a -> "mem".equals(a.getMetric()) && "open".equals(a.getStatus())));
        assertEquals(previous + 1, alertNotices());
    }

    @Test void reachabilitySurvivesSeparateProbeTransactionsAndNotifiesRecoveryOnce() {
        long before = alertNotices();
        for (int i = 0; i < 4; i++) hostService.recordProbe(host.getId(), false, "SSH 连接超时");
        assertEquals(before + 1, alertNotices());
        assertEquals(3, hosts.findById(host.getId()).orElseThrow().probeFailures());
        hostService.recordProbe(host.getId(), true, null);
        hostService.recordProbe(host.getId(), true, null);
        assertEquals(before + 2, alertNotices());
        assertEquals(0, alerts.countByHostIdAndStatusNot(host.getId(), OpsAlert.STATUS_RESOLVED));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {22, 2222})
    void resettingFingerprintEndsOldProbeAlertWithoutRecoveryNotification(int port) {
        Long id = host.getId();
        String operator = owner.getUsername();
        for (int i = 0; i < 3; i++) hostService.recordProbe(id, false, "SSH 连接超时");
        assertEquals(1, alerts.countByHostIdAndStatusNot(id, OpsAlert.STATUS_RESOLVED));
        assertTrue(hosts.pollableHostIds().contains(id));
        long before = alertNotices();

        var request = new com.aiops.host.HostService.HostRequest(host.getName(), host.getHost(),
            port, host.getUsername(), "", null);
        request.setHostKeyFp("");
        hostService.update(id, request, operator);
        assertEquals(0, alerts.countByHostIdAndStatusNot(id, OpsAlert.STATUS_RESOLVED));
        assertTrue(!hosts.pollableHostIds().contains(id));
        hostService.confirmFingerprint(id, operator, host.getHost(), port, "ssh-ed25519", host.getHostKeyFp());
        assertTrue(hosts.pollableHostIds().contains(id));
        hostService.recordProbe(id, true, null);
        hostService.recordProbe(id, true, null);
        assertEquals(before, alertNotices());
    }

    private long alertNotices() {
        return notices.findTop50ByUserIdOrderByCreatedAtDesc(admin.getId()).stream()
            .filter(n -> AlertNotifier.NOTICE_TYPE_GOVERNANCE.equals(n.getType()))
            .count();
    }

    private SysUser user(String name, String role) {
        SysUser u = new SysUser();
        u.setUsername(name);
        u.setNickname(name);
        u.setPassword("test-password-hash");
        u.setStatus(1);
        u.setRole(role);
        return users.saveAndFlush(u);
    }
}
