package com.aiops.alert;

import com.aiops.agent.DutyDiagnosisService;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.repo.AlertRepositories;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 告警列表与统计的归属边界（R03 / R22）。
 *
 * <p>真实 H2 仓储 + 控制器，不 mock 查询：普通用户只能看到自己主机的告警，
 * 主机删除后的历史记录只对管理员可见；级别单独筛选不能被忽略。
 */
@SpringBootTest
@ActiveProfiles("test")
class AlertControllerVisibilityIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired AlertController controller;
    @Autowired AlertRepositories.OpsAlertRepo alerts;
    @Autowired AlertRepositories.AlertDiagnosisRepo diagnoses;
    @Autowired javax.sql.DataSource database;
    @Autowired org.springframework.transaction.PlatformTransactionManager manager;
    @Autowired com.aiops.repo.MetricRepositories.HostMetricRepo metrics;
    @Autowired AlertRepositories.AlertRuleRepo rules;
    @Autowired HostRepositories.HostRepo hosts;
    @Autowired UserRepositories.UserRepo users;
    @MockitoBean DutyDiagnosisService duty;

    private SysUser admin;
    private SysUser userA;
    private SysUser userB;
    private Host hostA;
    private Host hostB;
    private OpsAlert alertA;
    private OpsAlert alertB;
    private OpsAlert orphan;

    @BeforeEach
    void setUp() {
        int n = SEQ.incrementAndGet();
        admin = user("alert_view_admin_" + n, SysUser.ROLE_ADMIN);
        userA = user("alert_view_a_" + n, SysUser.ROLE_USER);
        userB = user("alert_view_b_" + n, SysUser.ROLE_USER);

        hostA = host("alert-view-a-" + n, userA.getUsername());
        hostB = host("alert-view-b-" + n, userB.getUsername());

        Instant now = Instant.now();
        alertA = alert(hostA, AlertRule.LEVEL_WARNING, OpsAlert.STATUS_OPEN, now);
        // 全局时间倒序里 B 的记录排在 A 前面，检验「过滤后再分页」而不是先取全局再过滤。
        alertB = alert(hostB, AlertRule.LEVEL_WARNING, OpsAlert.STATUS_OPEN, now.plusSeconds(1));
        // 主机被删除后只剩快照：只有管理员能看到。
        orphan = alert(999_000L + n, "deleted-host-" + n,
            AlertRule.LEVEL_CRITICAL, OpsAlert.STATUS_OPEN, now.plusSeconds(2));
    }

    @Test
    void userSeesOnlyOwnHostAlertsEvenBeyondPaginationBoundary() {
        List<AlertController.AlertView> mine = list(userA.getUsername(), null, null, 1);

        assertEquals(1, mine.size());
        assertEquals(hostA.getId(), mine.get(0).hostId(),
            "普通用户的分页必须在归属过滤之后进行");
        assertFalse(ids(mine).contains(alertB.getId()));
        assertFalse(ids(mine).contains(orphan.getId()), "主机删除后的记录不能给普通用户");

        List<AlertController.AlertView> b = list(userB.getUsername(), null, null, 100);
        assertTrue(ids(b).contains(alertB.getId()));
        assertFalse(ids(b).contains(alertA.getId()));
    }

    @Test
    void adminSeesOrphanButUserStatsExcludeIt() {
        List<AlertController.AlertView> all = list(admin.getUsername(), null, null, 500);
        assertTrue(ids(all).contains(orphan.getId()), "管理员应看到主机删除后的历史告警");

        AlertController.Stats mine = stats(userA.getUsername());
        assertEquals(1, mine.open(), "用户统计只覆盖自己主机的告警");
        assertEquals(0, mine.critical());
        assertEquals(0, mine.ack());
        assertEquals(0, mine.resolvedToday());
    }

    @Test
    void levelOnlyFilterIsApplied() {
        List<AlertController.AlertView> userCritical = list(userA.getUsername(), null, "critical", 100);
        assertTrue(userCritical.isEmpty(), "普通用户没有 critical 告警时不能返回 warning");

        List<AlertController.AlertView> adminCritical = list(admin.getUsername(), null, "critical", 500);
        assertTrue(adminCritical.stream().allMatch(v -> AlertRule.LEVEL_CRITICAL.equals(v.level())));
        assertTrue(ids(adminCritical).contains(orphan.getId()));
        assertFalse(ids(adminCritical).contains(alertA.getId()));
        assertFalse(ids(adminCritical).contains(alertB.getId()));
    }

    @Test
    void invalidFilterValuesReturn400() {
        BizException status = assertThrows(BizException.class,
            () -> list(admin.getUsername(), "openish", null, 10));
        assertEquals(400, status.getCode());
        BizException level = assertThrows(BizException.class,
            () -> list(admin.getUsername(), null, "fatal", 10));
        assertEquals(400, level.getCode());
    }

    @Test
    void pagesAndMatchingCountUseTheSameFilters() {
        Host second = host("page-b-" + SEQ.get(), userA.getUsername());
        Host third = host("page-c-" + SEQ.get(), userA.getUsername());
        alert(second, AlertRule.LEVEL_WARNING, OpsAlert.STATUS_OPEN, alertA.getLastAt());
        alert(third, AlertRule.LEVEL_WARNING, OpsAlert.STATUS_OPEN, alertA.getLastAt());
        var firstPage = controller.list("open", "warning", 2, 0, request(userA.getUsername())).getData();
        var secondPage = controller.list("open", "warning", 2, 1, request(userA.getUsername())).getData();
        var stats = controller.stats("open", "warning", request(userA.getUsername())).getData();
        assertEquals(3, stats.matched());
        assertEquals(3, firstPage.size() + secondPage.size());
        assertEquals(3, java.util.stream.Stream.concat(firstPage.stream(), secondPage.stream())
            .map(AlertController.AlertView::id).distinct().count());
    }

    @Test
    void diagnosisIsScopedDeduplicatedAndLinkedWithoutChangingAlertStatus() throws InterruptedException {
        Long id = alertA.getId();
        assertEquals(403, assertThrows(BizException.class,
            () -> controller.diagnose(id, request(userB.getUsername()))).getCode());
        assertEquals(403, assertThrows(BizException.class,
            () -> controller.diagnose(id, request(admin.getUsername()))).getCode());
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(duty.run(eq(userA.getUsername()), eq(hostA.getId()), anyString(), anyString()))
            .thenAnswer(call -> {
                entered.countDown();
                assertTrue(release.await(10, TimeUnit.SECONDS));
                return new DutyDiagnosisService.Outcome(42L, "unknown", "", "缺少历史进程信息", true);
            });
        try {
            var first = controller.diagnose(id, request(userA.getUsername())).getData();
            assertEquals(AlertDiagnosis.Status.RUNNING, first.status());
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertEquals(first, controller.diagnose(id, request(userA.getUsername())).getData());
        } finally {
            release.countDown();
        }
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            var row = list(userA.getUsername(), "open", null, 20).stream()
                .filter(a -> a.id().equals(id)).findFirst().orElseThrow();
            assertEquals(OpsAlert.STATUS_OPEN, row.status());
            assertEquals(new AlertDiagnosis.View(AlertDiagnosis.Status.INCONCLUSIVE, 42L, "缺少历史进程信息"),
                row.diagnosis());
        });
        verify(duty, times(1)).run(eq(userA.getUsername()), eq(hostA.getId()),
            contains("CPU 使用率 (%)，告警记录值 95.0"), anyString());
        assertTrue(list(admin.getUsername(), null, null, 500).stream().allMatch(row -> row.diagnosis() == null));
    }

    @Test
    void rollingNodeKeepsQueuedDiagnosisAndCanRecoverItAfterLeaseLoss() {
        var nodes = new com.aiops.config.TestClusterLeases(database, manager);
        var queue = new java.util.ArrayDeque<Runnable>();
        var tx = new org.springframework.transaction.support.TransactionTemplate(manager);
        var producer = new AlertDiagnosisService(diagnoses, alerts, metrics, duty, queue::add, tx);
        var newcomer = new AlertDiagnosisService(diagnoses, alerts, metrics, duty, queue::add, tx);
        org.springframework.test.util.ReflectionTestUtils.setField(producer, "leases", nodes.first);
        org.springframework.test.util.ReflectionTestUtils.setField(newcomer, "leases", nodes.second);
        var id = alertA.getId();
        assertEquals(AlertDiagnosis.Status.RUNNING, producer.submit(id, userA, alert -> {}).status());
        newcomer.markInterrupted();
        var active = diagnoses.findByUserIdAndAlertId(userA.getId(), id).orElseThrow();
        assertEquals(AlertDiagnosis.Status.RUNNING, active.status());
        nodes.expire("alert:diagnosis:" + active.id());
        newcomer.recoverClusterDiagnoses();
        assertEquals(AlertDiagnosis.Status.FAILED, diagnoses.findById(active.id()).orElseThrow().status());
        assertThrows(com.aiops.config.DistributedLeaseService.LeaseLostException.class, queue.remove()::run);
        when(duty.run(eq(userA.getUsername()), eq(hostA.getId()), anyString(), anyString()))
            .thenReturn(new DutyDiagnosisService.Outcome(42L, "unknown", "", "证据不足", true));
        newcomer.submit(id, userA, alert -> {});
        queue.remove().run();
        assertEquals(AlertDiagnosis.Status.INCONCLUSIVE, diagnoses.findById(active.id()).orElseThrow().status());
    }

    private List<AlertController.AlertView> list(String username, String status, String level, int limit) {
        return controller.list(status, level, limit, 0, request(username)).getData();
    }

    private AlertController.Stats stats(String username) {
        return controller.stats(null, null, request(username)).getData();
    }

    private static MockHttpServletRequest request(String username) {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/alerts");
        req.setAttribute(AuthInterceptor.ATTR_USERNAME, username);
        return req;
    }

    private static List<Long> ids(List<AlertController.AlertView> rows) {
        return rows.stream().map(AlertController.AlertView::id).toList();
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

    private Host host(String name, String owner) {
        Host h = new Host();
        h.setName(name);
        h.setHost(name + ".example.invalid");
        h.setPort(22);
        h.setUsername("root");
        h.setPasswordEnc("test-enc");
        h.setCreatedBy(owner);
        return hosts.saveAndFlush(h);
    }

    private OpsAlert alert(Host host, String level, String status, Instant at) {
        return alert(host.getId(), host.getName(), level, status, at);
    }

    private OpsAlert alert(Long hostId, String hostName, String level, String status, Instant at) {
        OpsAlert a = new OpsAlert();
        a.setRuleId(1L);
        a.setRuleName("visibility-rule");
        a.setHostId(hostId);
        a.setHostName(hostName);
        a.setMetric(AlertRule.METRIC_CPU);
        a.setValue(95.0);
        a.setThreshold(80.0);
        a.setLevel(level);
        a.setStatus(status);
        a.setFireCount(1);
        a.setFirstAt(at);
        a.setLastAt(at);
        return alerts.saveAndFlush(a);
    }
}
