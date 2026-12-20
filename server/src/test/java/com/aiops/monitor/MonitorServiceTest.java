package com.aiops.monitor;

import com.aiops.alert.OpsAlert;
import com.aiops.host.Host;
import com.aiops.host.HostSummaryRow;
import com.aiops.host.HostService;
import com.aiops.metric.HostMetric;
import com.aiops.metric.MetricSettingsService;
import com.aiops.repo.AlertRepositories;
import com.aiops.repo.MetricRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import com.aiops.config.SystemConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 监控总览的新鲜度与批量查询边界（R13 / R23）。
 *
 * <p>旧状态不能继续算「当前在线」，过期指标必须返回 null 并标记 stale；
 * 同时每台主机不能各查一次最新指标与告警数。
 */
class MonitorServiceTest {

    private final HostService hostService = mock(HostService.class);
    private final MetricRepositories.HostMetricRepo metricRepo =
        mock(MetricRepositories.HostMetricRepo.class);
    private final AlertRepositories.OpsAlertRepo alertRepo =
        mock(AlertRepositories.OpsAlertRepo.class);
    private final UserRepositories.UserRepo users = mock(UserRepositories.UserRepo.class);
    private final SystemConfigService config = mock(SystemConfigService.class);
    private final MonitorService service = new MonitorService(hostService, metricRepo, alertRepo, users, config);

    @Test
    void liveReturnsNoMeasurementsWithoutHostAccess() {
        var response = service.live("alice", 0);
        assertTrue(response.samples().isEmpty());
        assertEquals(0, response.summary().total());
        verify(metricRepo, never()).liveSamples(anyList(), any(), any());
    }

    @Test
    void liveRestrictsHistoryToVisibleHostsAndFiveMinutes() {
        Instant at = Instant.now().minusSeconds(2);
        when(hostService.listVisibleSummaries("alice")).thenReturn(List.of(host(7L, "one", Host.STATUS_ONLINE, at)));
        when(metricRepo.liveSamples(org.mockito.ArgumentMatchers.eq(List.of(7L)), any(), any()))
            .thenReturn(List.<Object[]>of(new Object[]{7L, at, 0.0, null, 51.0}));
        var first = service.live("alice", Long.MIN_VALUE);
        assertEquals(300000L, first.end().toEpochMilli() - first.start().toEpochMilli());
        assertEquals(0.0, first.samples().getFirst().cpu());
        assertNull(first.samples().getFirst().mem());
        assertEquals(51.0, first.samples().getFirst().disk());
        var next = service.live("alice", first.end().toEpochMilli());
        assertEquals(first.end().toEpochMilli() - 15000L, next.start().toEpochMilli());
        var reset = service.live("alice", Long.MAX_VALUE);
        assertEquals(300000L, reset.end().toEpochMilli() - reset.start().toEpochMilli());
    }

    @BeforeEach
    void account() {
        SysUser user = new SysUser(); user.setId(1L);
        when(users.findByUsername("alice")).thenReturn(java.util.Optional.of(user));
    }

    @Test
    void staleProbeBecomesUnknownAndStaleMetricBecomesNull() {
        Instant now = Instant.now();
        HostSummaryRow fresh = host(1L, "fresh", Host.STATUS_ONLINE, now.minusSeconds(30));
        HostSummaryRow old = host(2L, "old", Host.STATUS_ONLINE, now.minus(Duration.ofMinutes(10)));

        HostMetric freshMetric = metric(1L, now.minusSeconds(20), 12.0);
        HostMetric oldMetric = metric(2L, now.minus(Duration.ofMinutes(10)), 99.0);

        when(hostService.listVisibleSummaries("alice")).thenReturn(List.of(fresh, old));
        when(metricRepo.latestByHostIds(List.of(1L, 2L)))
            .thenReturn(List.of(freshMetric, oldMetric));
        when(alertRepo.countScopedOpenByHostIds(List.of(1L, 2L), "alice", 1L, true, OpsAlert.STATUS_RESOLVED))
            .thenReturn(List.<Object[]>of(new Object[]{1L, 2L}));

        MonitorService.MonitorSummary s = service.summary("alice");

        assertEquals(2, s.total());
        assertEquals(1, s.online());
        assertEquals(1, s.unknown());
        assertEquals(2, s.openAlerts());

        MonitorService.HostSummary freshRow = s.hosts().get(0);
        assertEquals(Host.STATUS_ONLINE, freshRow.status());
        assertEquals(12.0, freshRow.cpu());
        assertFalse(freshRow.stale());

        MonitorService.HostSummary oldRow = s.hosts().get(1);
        assertEquals(Host.STATUS_UNKNOWN, oldRow.status(), "超过新鲜度窗口的探测状态不能算在线");
        assertNull(oldRow.cpu(), "过期指标不能作为当前值返回");
        assertNull(oldRow.disk());
        assertTrue(oldRow.stale());

        // 批量读取：不能逐台查最新指标/告警数（R23）。
        verify(metricRepo, never()).findFirstByHostIdOrderByCollectedAtDesc(anyLong());
        verify(alertRepo, never()).countByHostIdAndStatusNot(anyLong(), any());
        verify(metricRepo).latestByHostIds(anyList());
        verify(alertRepo).countScopedOpenByHostIds(anyList(), any(), anyLong(), org.mockito.ArgumentMatchers.anyBoolean(), any());
    }

    @Test
    void freshnessBoundaryTreatsFutureAndMissingHorizonAsSpecified() {
        Instant now = Instant.now();
        assertTrue(MonitorService.isFresh(now, now.minus(Duration.ofMinutes(5)),
            Duration.ofMinutes(5)));
        assertFalse(MonitorService.isFresh(now, now.minus(Duration.ofMinutes(5)).minusSeconds(1),
            Duration.ofMinutes(5)));
        assertTrue(MonitorService.isFresh(now, now.plusSeconds(10), Duration.ofMinutes(1)),
            "时钟偏差导致的未来时间点按新鲜处理");
        assertFalse(MonitorService.isFresh(now, null, Duration.ofMinutes(1)));
    }

    /**
     * 采集间隔调大后，固定 3 分钟的新鲜度窗口会把每一次正常采样都判成过期。
     * 窗口必须跟着每台主机自己的间隔走。
     */
    @Test
    void metricFreshnessFollowsPerHostInterval() {
        Instant now = Instant.now();
        HostSummaryRow h = host(1L, "slow", Host.STATUS_ONLINE, now.minusSeconds(20));
        // 8 分钟前的样本：间隔 10 分钟的主机上属于新鲜
        HostMetric m = metric(1L, now.minus(Duration.ofMinutes(8)), 21.0);

        when(hostService.listVisibleSummaries("alice")).thenReturn(List.of(h));
        when(metricRepo.latestByHostIds(List.of(1L))).thenReturn(List.of(m));
        when(alertRepo.countScopedOpenByHostIds(anyList(), any(), anyLong(), org.mockito.ArgumentMatchers.anyBoolean(), any())).thenReturn(List.of());
        MetricSettingsService settings = mock(MetricSettingsService.class);
        when(settings.getAll(List.of(1L))).thenReturn(Map.of(1L,
            new MetricSettingsService.Settings(true, 7, 600, "all", "all")));
        service.setSettings(settings);

        MonitorService.HostSummary row = service.summary("alice").hosts().get(0);

        assertEquals(21.0, row.cpu(), "10 分钟间隔的主机，8 分钟前的样本仍是新鲜的");
        assertFalse(row.stale());
    }

    /** 采集被关掉的主机不会再有新样本，最新值不能继续当成「当前」。 */
    @Test
    void disabledCollectionIsNotFresh() {
        Instant now = Instant.now();
        HostSummaryRow h = host(1L, "paused", Host.STATUS_ONLINE, now.minusSeconds(10));
        HostMetric m = metric(1L, now.minusSeconds(5), 33.0);

        when(hostService.listVisibleSummaries("alice")).thenReturn(List.of(h));
        when(metricRepo.latestByHostIds(List.of(1L))).thenReturn(List.of(m));
        when(alertRepo.countScopedOpenByHostIds(anyList(), any(), anyLong(), org.mockito.ArgumentMatchers.anyBoolean(), any())).thenReturn(List.of());
        MetricSettingsService settings = mock(MetricSettingsService.class);
        when(settings.getAll(List.of(1L))).thenReturn(Map.of(1L,
            new MetricSettingsService.Settings(false, 7, 10, "all", "all")));
        service.setSettings(settings);

        MonitorService.HostSummary row = service.summary("alice").hosts().get(0);

        assertNull(row.cpu(), "停采主机的最新值不能算当前值");
        assertTrue(row.stale());
        // 探测状态独立：主机仍在线
        assertEquals(Host.STATUS_ONLINE, row.status());
    }

    private static HostSummaryRow host(Long id, String name, String status, Instant checkedAt) {
        return new HostSummaryRow(id, name, "10.0.0." + id, 22, status, null, checkedAt);
    }

    private static HostMetric metric(Long hostId, Instant at, double cpu) {
        HostMetric m = new HostMetric();
        m.setHostId(hostId);
        m.setCollectedAt(at);
        m.setCpuPct(cpu);
        m.setMemPct(40.0);
        m.setDiskPct(50.0);
        m.setLoad1(1.0);
        return m;
    }
}
