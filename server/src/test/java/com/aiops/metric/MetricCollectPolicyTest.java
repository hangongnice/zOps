package com.aiops.metric;

import com.aiops.audit.AuditQueryService;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.MetricRepositories;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 后台采集的执行口径：启停、间隔、保留期与并发准入。
 *
 * <p>这几条决定「采集到底有没有按用户设置跑」：
 * 关掉的主机不再产生新样本但历史照样按保留期清理；间隔没到不重复采；
 * 实际 SSH 尝试遵守间隔；队列拒绝或闸门忙未发起 SSH 时允许下一拍重试；
 * 已删除主机的历史由最大保留期兜底清理。
 */
class MetricCollectPolicyTest {

    private static final String SAMPLE = String.join("\n",
        "@@CPU1",
        "cpu  1000 50 300 8000 200 0 20 0 0 0",
        "@@CPU2",
        "cpu  1100 60 340 8300 230 0 25 0 0 0",
        "@@MEM",
        "MemTotal:        8000000 kB",
        "MemAvailable:    2000000 kB",
        "@@DISK",
        "/dev/sda1 41152736 12345678 26700000 32% /",
        "@@LOAD",
        "0.75 0.60 0.50 1/234 5678",
        "@@NET",
        "   eth0: 1000 10 0 0 0 0 0 0 2000 20 0 0 0 0 0 0",
        "@@BLOCKS",
        "sda");

    private final HostRepositories.HostRepo hostRepo = mock(HostRepositories.HostRepo.class);
    private final MetricRepositories.HostMetricRepo metricRepo =
        mock(MetricRepositories.HostMetricRepo.class);
    private final HostService hostService = mock(HostService.class);
    private final SshExecutor ssh = mock(SshExecutor.class);
    private final SystemConfigService config = mock(SystemConfigService.class);
    private final com.aiops.alert.AlertEngine alertEngine = mock(com.aiops.alert.AlertEngine.class);
    private final AuditQueryService audit = mock(AuditQueryService.class);
    private final MetricSettingsService settings = mock(MetricSettingsService.class);

    private SshReadGate gate;
    private MetricCollectService service;
    private Host host;

    @BeforeEach
    void setUp() {
        gate = new SshReadGate(8); // 默认 4 个采集槽、2 个探活槽、2 个交互槽
        service = new MetricCollectService(hostRepo, metricRepo, hostService, ssh, gate,
            config, alertEngine, audit);
        service.setSettings(settings);

        host = new Host();
        host.setHostKeyFp("SHA256:" + "A".repeat(43));
        host.setId(1L);
        host.setName("web-01");
        host.setHost("10.0.0.1");
        host.setPort(22);
        host.setUsername("tester");
        host.setPasswordEnc("enc");
        host.setCreatedBy("alice");

        when(hostRepo.findAll()).thenReturn(List.of(host));
        when(hostRepo.existsById(anyLong())).thenReturn(true);
        when(hostService.decryptPassword(any(Host.class))).thenReturn("pw");
        when(metricRepo.save(any(HostMetric.class)))
            .thenAnswer(inv -> inv.getArgument(0));
        when(ssh.exec(any(Host.class), eq("pw"), eq(MetricCollectService.COLLECT_COMMAND), eq(30)))
            .thenReturn(new SshExecutor.SshExecResult(0, SAMPLE, "", 25, false, null));
    }

    private void givenSettings(boolean enabled, int retentionDays, int intervalSeconds) {
        when(settings.get(1L)).thenReturn(new MetricSettingsService.Settings(
            enabled, retentionDays, intervalSeconds, "all", "all"));
    }

    @AfterEach
    void releasePool() { service.shutdown(); }

    @Test
    void twoNodesShareAttemptTimeAndManualSamplesRespectActiveWork() {
        var db = new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:h2:mem:metric_"
            + java.util.UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var nodes = new com.aiops.config.TestClusterLeases(db, new org.springframework.jdbc.support.JdbcTransactionManager(db));
        var other = new MetricCollectService(hostRepo, metricRepo, hostService, ssh, new SshReadGate(4),
            config, alertEngine, audit);
        other.setSettings(settings);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "leases", nodes.first);
        org.springframework.test.util.ReflectionTestUtils.setField(other, "leases", nodes.second);
        givenSettings(true, 3, 600);
        when(hostService.require(1L)).thenReturn(host);
        try {
            service.tick();
            other.tick();
            verify(metricRepo).save(any(HostMetric.class));
            var occupied = nodes.first.reserveWork("metric:collect:1").orElseThrow();
            try {
                var busy = org.junit.jupiter.api.Assertions.assertThrows(com.aiops.common.BizException.class,
                    () -> other.collectNow(1L, "tester"));
                assertEquals(429, busy.getCode());
            } finally { nodes.first.releaseWork(occupied); }
            nodes.jdbc.update("UPDATE distributed_task_lease SET updated_at=TIMESTAMPADD(SECOND,-601,CURRENT_TIMESTAMP(3))"
                + " WHERE lease_key='metric:attempt:1'");
            other.tick();
            verify(metricRepo, times(2)).save(any(HostMetric.class));
            other.collectNow(1L, "tester");
            verify(metricRepo, times(3)).save(any(HostMetric.class));
        } finally { other.shutdown(); }
    }

    @Test
    @DisplayName("关掉采集的主机不再产生样本，但历史仍按保留期清理")
    void disabledHostStopsCollectingButStillPrunes() {
        var configs = mock(com.aiops.repo.NoticeRepositories.SysConfigRepo.class);
        service.setSettings(new MetricSettingsService(config, metricRepo, configs, 10000));
        when(config.all()).thenReturn(java.util.Map.of("ops.metric_host.1", "{\"enabled\":false,\"retentionDays\":3}"));

        service.cleanupExpired();

        verify(ssh, never()).exec(any(), any(), any(), anyInt());
        verify(metricRepo, never()).save(any());
        verify(metricRepo).deleteByHostIdOlderThanBatch(eq(1L), any(Instant.class));
    }

    @Test
    void corruptRetentionCannotShortenHistoryToTheSamplingDefault() {
        var configs = mock(com.aiops.repo.NoticeRepositories.SysConfigRepo.class);
        service.setSettings(new MetricSettingsService(config, metricRepo, configs, 10000));
        Host other = new Host();
        other.setId(2L);
        when(hostRepo.findAll()).thenReturn(List.of(host, other));
        when(config.all()).thenReturn(java.util.Map.of("ops.metric_host.1", "{bad",
            "ops.metric_host.2", "{\"retentionDays\":3}"));
        service.cleanupExpired();
        var cutoff = org.mockito.ArgumentCaptor.forClass(Instant.class);
        verify(metricRepo).deleteOlderThanBatch(cutoff.capture());
        verify(metricRepo).deleteByHostIdOlderThanBatch(1L, cutoff.getValue());
        verify(metricRepo).deleteByHostIdOlderThanBatch(2L, cutoff.getValue().plus(Duration.ofDays(27)));
    }

    @Test
    @DisplayName("保留期按每台主机的设置算，不是固定 7 天")
    void retentionUsesPerHostSetting() {
        when(settings.retentionForCleanup(List.of(1L))).thenReturn(java.util.Map.of(1L, 3));
        Instant before = Instant.now().minus(Duration.ofDays(3));

        service.cleanupExpired();

        org.mockito.ArgumentCaptor<Instant> cutoff =
            org.mockito.ArgumentCaptor.forClass(Instant.class);
        verify(metricRepo).deleteByHostIdOlderThanBatch(eq(1L), cutoff.capture());
        // 允许一点执行耗时，但不能是 7 天前
        assertTrue(Math.abs(Duration.between(cutoff.getValue(), before).getSeconds()) < 30,
            "保留期截止点应按 3 天算，实际是 " + cutoff.getValue());
    }

    @Test
    @DisplayName("已删除主机的历史由最大保留期兜底清理")
    void deletedHostsHistoryPrunedByMaxRetention() {
        when(hostRepo.findAll()).thenReturn(List.of());
        Instant before = Instant.now().minus(Duration.ofDays(
            MetricSettingsService.MAX_RETENTION_DAYS));

        service.cleanupExpired();

        org.mockito.ArgumentCaptor<Instant> cutoff =
            org.mockito.ArgumentCaptor.forClass(Instant.class);
        verify(metricRepo).deleteOlderThanBatch(cutoff.capture());
        assertTrue(Math.abs(Duration.between(cutoff.getValue(), before).getSeconds()) < 30,
            "兜底清理应按 30 天算，实际是 " + cutoff.getValue());
    }

    @Test
    @DisplayName("间隔没到不重复采集：采过一次就等下一个间隔")
    void intervalPreventsImmediateRecollect() {
        givenSettings(true, 7, 600);

        service.tick();
        service.tick();

        verify(ssh, times(1)).exec(any(), eq("pw"), eq(MetricCollectService.COLLECT_COMMAND), eq(30));
        verify(metricRepo, times(1)).save(any(HostMetric.class));
    }

    @Test
    @DisplayName("离线主机已经尝试过SSH，仍须遵守600秒间隔")
    void failedSshAttemptObservesConfiguredInterval() {
        givenSettings(true, 7, 600);
        when(ssh.exec(any(Host.class), eq("pw"), eq(MetricCollectService.COLLECT_COMMAND), eq(30)))
            .thenReturn(SshExecutor.SshExecResult.failed("连接失败", 10, false));

        service.tick();
        service.tick();

        verify(ssh, times(1)).exec(any(), eq("pw"), eq(MetricCollectService.COLLECT_COMMAND), eq(30));
        verify(metricRepo, never()).save(any());
    }

    @Test
    @DisplayName("手动采集成功后，后台这一拍不再重复采")
    void manualCollectUpdatesTheAttemptClock() {
        givenSettings(true, 7, 600);
        when(hostService.require(1L)).thenReturn(host);

        service.collectNow(1L, "alice");
        service.tick();

        verify(ssh, times(1)).exec(any(), eq("pw"), eq(MetricCollectService.COLLECT_COMMAND), eq(30));
    }

    @Test
    @DisplayName("同一台主机被别的读取占着时，后台采集跳过而不是并发开第二条 SSH")
    void backgroundSkipsWhenHostIsBusy() {
        givenSettings(true, 7, 600);

        try (SshReadGate.Permit held = gate.tryAcquire(1L)) {
            assertTrue(held != null, "许可应当拿到");
            service.tick();

            verify(ssh, never()).exec(any(), eq("pw"), eq(MetricCollectService.COLLECT_COMMAND), eq(30));
            verify(metricRepo, never()).save(any());
        }
        service.tick();
        verify(ssh, times(1)).exec(any(), eq("pw"), eq(MetricCollectService.COLLECT_COMMAND), eq(30));
    }

    @Test
    @DisplayName("队列拒绝没有开始SSH，释放容量后不必等待600秒")
    void queueRejectionDoesNotConsumeInterval() throws Exception {
        givenSettings(true, 7, 600);
        ExecutorService pool = (ExecutorService) org.springframework.test.util.ReflectionTestUtils.getField(service, "pool");
        CountDownLatch started = new CountDownLatch(4);
        CountDownLatch release = new CountDownLatch(1);
        List<Future<?>> blockers = new ArrayList<>();
        try {
            for (int i = 0; i < 4; i++) blockers.add(pool.submit(() -> {
                started.countDown();
                try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < 16; i++) blockers.add(pool.submit(() -> {}));
            service.tick();
            verify(ssh, never()).exec(any(), any(), any(), anyInt());
        } finally { release.countDown(); }
        for (Future<?> blocker : blockers) blocker.get(5, TimeUnit.SECONDS);
        service.tick();
        verify(ssh, times(1)).exec(any(), eq("pw"), eq(MetricCollectService.COLLECT_COMMAND), eq(30));
    }

    @Test
    @DisplayName("固定次序的 30 台主机在容量不足时轮转，线程和队列保持有界")
    void fixedOrderDoesNotStarveWhenTheQueueIsFull() {
        var hosts = new ArrayList<Host>();
        for (long id = 1; id <= 30; id++) { Host h = new Host(); h.setHostKeyFp(host.getHostKeyFp()); h.setId(id); h.setName("host-" + id); hosts.add(h); }
        when(hostRepo.findAll()).thenReturn(hosts);
        when(settings.get(anyLong())).thenReturn(new MetricSettingsService.Settings(true, 7, 10, "all", "all"));
        var attempts = new java.util.concurrent.ConcurrentHashMap<Long, Long>();
        var maxRoundWaits = new java.util.concurrent.ConcurrentHashMap<Long, Long>();
        var roundStart = new java.util.concurrent.atomic.AtomicLong();
        var active = new java.util.concurrent.atomic.AtomicInteger();
        var peak = new java.util.concurrent.atomic.AtomicInteger();
        long started = System.nanoTime();
        when(ssh.exec(any(Host.class), eq("pw"), eq(MetricCollectService.COLLECT_COMMAND), eq(30)))
            .thenAnswer(inv -> {
                Host h = inv.getArgument(0);
                long now = System.nanoTime();
                attempts.putIfAbsent(h.getId(), TimeUnit.NANOSECONDS.toMillis(now - started));
                maxRoundWaits.merge(h.getId(), TimeUnit.NANOSECONDS.toMillis(now - roundStart.get()), Math::max);
                int concurrent = active.incrementAndGet(); peak.accumulateAndGet(concurrent, Math::max);
                try { Thread.sleep(60); } finally { active.decrementAndGet(); }
                return h.getId() % 5 == 0 ? SshExecutor.SshExecResult.failed("offline", 60, false)
                    : new SshExecutor.SshExecResult(0, SAMPLE, "", 60, false, null);
            });
        @SuppressWarnings("unchecked") var lastAttempt = (java.util.Map<Long, Instant>)
            org.springframework.test.util.ReflectionTestUtils.getField(service, "lastAttempt");
        for (int round = 0; round < 3 && attempts.size() < 30; round++) {
            roundStart.set(System.nanoTime());
            service.collectAll();
            lastAttempt.clear(); // 模拟每台主机采集间隔已经到期，而不让测试等待 10 秒
        }
        assertEquals(30, attempts.size());
        assertTrue(peak.get() <= 4);
        var pool = (java.util.concurrent.ThreadPoolExecutor) org.springframework.test.util.ReflectionTestUtils.getField(service, "pool");
        assertEquals(16, pool.getQueue().remainingCapacity() + pool.getQueue().size());
        long maxWait = attempts.values().stream().mapToLong(Long::longValue).max().orElseThrow();
        System.out.println("30-host synthetic first-attempt waits (ms): " + new java.util.TreeMap<>(attempts));
        System.out.println("30-host maximum per-round queue waits (ms): " + new java.util.TreeMap<>(maxRoundWaits));
        System.out.println("30-host synthetic max wait: " + maxWait + " ms; peak workers: " + peak.get());
        assertTrue(maxWait < 10_000);
    }

    @Test
    void samplingTickDoesNotPerformRetentionDeletes() {
        givenSettings(true, 7, 10);
        service.tick();
        verify(metricRepo, never()).deleteByHostIdOlderThanBatch(anyLong(), any(Instant.class));
        verify(metricRepo, never()).deleteOlderThanBatch(any(Instant.class));
    }

    @Test
    @DisplayName("孤儿设置键的清理按真实存在性判断，不靠快照")
    void pruneChecksHostExistence() {
        givenSettings(true, 7, 10);
        when(hostRepo.currentHostIds()).thenReturn(java.util.Set.of(2L));
        service.cleanupExpired();
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.function.Supplier<java.util.Set<Long>>> ids =
            org.mockito.ArgumentCaptor.forClass(java.util.function.Supplier.class);
        verify(settings).pruneOrphans(ids.capture());
        assertEquals(java.util.Set.of(2L), ids.getValue().get());
    }

    @Test
    @DisplayName("采集到磁盘与网卡快照，落库时带上设备计数")
    void collectedSampleCarriesDeviceCounters() {
        givenSettings(true, 7, 10);
        String out = String.join("\n",
            "@@CPU1", "cpu  1000 50 300 8000 200 0 20 0 0 0",
            "@@CPU2", "cpu  1100 60 340 8300 230 0 25 0 0 0",
            "@@MEM", "MemTotal: 8000000 kB", "MemAvailable: 2000000 kB",
            "@@DISK", "/dev/sda1 41152736 12345678 26700000 32% /",
            "@@LOAD", "0.75 0.60 0.50 1/234 5678",
            "@@NET", "   eth0: 1000 10 0 0 0 0 0 0 2000 20 0 0 0 0 0 0",
            "@@BLOCKS", "sda",
            "@@DISKSTATS", "   8       0 sda 100 0 2000 0 50 0 4000 0 0 0 0");
        when(ssh.exec(any(Host.class), eq("pw"), eq(MetricCollectService.COLLECT_COMMAND), eq(30)))
            .thenReturn(new SshExecutor.SshExecResult(0, out, "", 25, false, null));

        service.tick();

        org.mockito.ArgumentCaptor<HostMetric> saved =
            org.mockito.ArgumentCaptor.forClass(HostMetric.class);
        verify(metricRepo).save(saved.capture());
        HostMetric m = saved.getValue();
        assertEquals(1_024_000L, m.getDiskReadBytes().longValue());
        assertEquals(2_048_000L, m.getDiskWriteBytes().longValue());
        assertTrue(m.getNetJson() != null && m.getNetJson().contains("eth0"));
        assertTrue(m.getDiskJson() != null && m.getDiskJson().contains("sda"));
    }

    @Test void orphanProbeCountForFixedInventory() {
        var configs = mock(com.aiops.repo.NoticeRepositories.SysConfigRepo.class);
        var rows = java.util.stream.LongStream.rangeClosed(1,128).mapToObj(id -> {
            var row = new com.aiops.config.SysConfig();
            row.setKey(MetricSettingsService.KEY_PREFIX + id);
            return row;
        }).toList();
        when(configs.findByKeyStartingWith(MetricSettingsService.KEY_PREFIX)).thenReturn(rows);
        service.setSettings(new MetricSettingsService(config, metricRepo, configs, 10000));
        when(hostRepo.currentHostIds()).thenReturn(new java.util.HashSet<>(
            java.util.stream.LongStream.rangeClosed(1,128).boxed().toList()));
        long start = System.nanoTime();
        service.cleanupExpired();
        long checks = org.mockito.Mockito.mockingDetails(hostRepo).getInvocations().stream()
            .filter(call -> call.getMethod().getName().equals("existsById")).count();
        System.out.printf("FIXED_ORPHAN_CHECKS configs=128 checks=%d elapsed_us=%d%n", checks, (System.nanoTime()-start)/1000);
        assertEquals(0,checks);
        var order = org.mockito.Mockito.inOrder(configs, hostRepo);
        order.verify(configs).findByKeyStartingWith(MetricSettingsService.KEY_PREFIX);
        order.verify(hostRepo).currentHostIds();
        verify(configs,never()).deleteById(org.mockito.ArgumentMatchers.anyString());
    }

}
