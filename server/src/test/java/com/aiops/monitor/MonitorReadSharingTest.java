package com.aiops.monitor;

import com.aiops.alert.OpsAlert;
import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.host.HostSummaryRow;
import com.aiops.metric.HostMetric;
import com.aiops.repo.AlertRepositories.OpsAlertRepo;
import com.aiops.repo.MetricRepositories.HostMetricRepo;
import com.aiops.repo.UserRepositories.UserRepo;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MonitorReadSharingTest {
    private static final Instant END = Instant.parse("2026-01-01T00:00:00Z");
    private static final HostSummaryRow ONE = new HostSummaryRow(
        1L, "one", "example.test", 22, Host.STATUS_ONLINE, null, END);
    private static final HostSummaryRow TWO = new HostSummaryRow(
        2L, "two", "example.test", 22, Host.STATUS_ONLINE, null, END);
    private final Clock clock = mock(Clock.class);
    private final HostService hosts = mock(HostService.class);
    private final HostMetricRepo metrics = mock(HostMetricRepo.class);
    private final OpsAlertRepo alerts = mock(OpsAlertRepo.class);
    private final UserRepo users = mock(UserRepo.class);
    private final MonitorService service = new MonitorService(
        hosts, metrics, alerts, users, mock(SystemConfigService.class), clock);

    MonitorReadSharingTest() {
        when(clock.instant()).thenReturn(END);
        for (long id : List.of(1L, 2L)) {
            var user = new SysUser();
            user.setId(id);
            when(users.findByUsername(id == 1 ? "a" : "b")).thenReturn(Optional.of(user));
        }
    }

    @Test
    void hundredReadersCheckAccessIndividuallyButShareOneTrendAndLiveQuery() throws Exception {
        var manager = spy(new DataSourceTransactionManager(new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL", "sa", "")));
        service.setTransactionManager(manager);
        var readers = new CountDownLatch(100);
        when(hosts.listVisibleIds(anyString())).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            readers.countDown();
            return List.of(2L, 1L);
        });
        when(metrics.fleetTrend(anyList(), any(), any(), eq(60))).thenAnswer(invocation -> {
            assertTrue(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
            assertTrue(readers.await(5, TimeUnit.SECONDS));
            return List.<Object[]>of(new Object[]{0, 42.0, null, null, 2L});
        });
        when(hosts.listVisibleSummaries("a")).thenReturn(List.of(ONE, TWO));
        when(hosts.listVisibleSummaries("b")).thenReturn(List.of(TWO, ONE));
        when(metrics.liveSamples(anyList(), any(), any())).thenAnswer(invocation -> {
            assertTrue(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
            return List.<Object[]>of(new Object[]{1L, END, 12.0, null, null});
        });
        when(alerts.countScopedOpenByHostIds(List.of(1L, 2L), "a", 1L, true, OpsAlert.STATUS_RESOLVED))
            .thenReturn(List.<Object[]>of(new Object[]{1L, 3L}));

        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = IntStream.range(0, 100).mapToObj(i -> pool.submit(() -> {
                String operator = i % 2 == 0 ? "a" : "b";
                assertEquals(42.0, service.trend(operator, 1).points().getLast().cpu());
                var live = service.live(operator, 0);
                assertEquals(12.0, live.samples().getFirst().cpu());
                assertEquals(i % 2 == 0 ? 1L : 2L, live.summary().hosts().getFirst().hostId());
                assertEquals(i % 2 == 0 ? 3 : 0, live.summary().openAlerts());
                return true;
            })).toList();
            for (var future : futures) assertTrue(future.get(10, TimeUnit.SECONDS));
        }
        verify(hosts, times(100)).listVisibleIds(anyString());
        verify(hosts, times(100)).listVisibleSummaries(anyString());
        verify(metrics).fleetTrend(List.of(1L, 2L), END.minusSeconds(3600), END, 60);
        verify(metrics).latestByHostIds(List.of(1L, 2L));
        verify(metrics).liveSamples(List.of(1L, 2L), END.minusSeconds(300), END);
        verify(manager, times(2)).getTransaction(any());
    }

    @Test
    void accessLossAndDifferentHoursNeverUsePreviousValues() {
        when(hosts.listVisibleIds("a")).thenReturn(List.of(1L, 2L), List.of(1L), List.of(1L), List.of());
        when(metrics.fleetTrend(eq(List.of(1L, 2L)), any(), any(), anyInt()))
            .thenReturn(List.<Object[]>of(new Object[]{0, 55.0, null, null, 2L}));
        when(hosts.listVisibleSummaries("a")).thenReturn(List.of(ONE, TWO), List.of(ONE), List.of());
        when(metrics.liveSamples(eq(List.of(1L, 2L)), any(), any()))
            .thenReturn(List.<Object[]>of(new Object[]{2L, END, 80.0, null, null}));

        assertEquals(55.0, service.trend("a", 1).points().getLast().cpu());
        assertNull(service.trend("a", 1).points().getLast().cpu());
        assertEquals(360, service.trend("a", 6).secondsPerPoint());
        assertEquals(0, service.trend("a", 1).points().getLast().hosts());
        assertEquals(2L, service.live("a", 0).samples().getFirst().hostId());
        assertTrue(service.live("a", 0).samples().isEmpty());
        assertEquals(0, service.live("a", 0).summary().total());
        verify(metrics, times(3)).fleetTrend(anyList(), any(), any(), anyInt());
        verify(metrics, times(2)).liveSamples(anyList(), any(), any());
    }

    @Test
    void adjacentCursorsTrimToExactOverlapAndNeverGoBackwards() {
        when(hosts.listVisibleSummaries("a")).thenReturn(List.of(ONE));
        when(metrics.liveSamples(anyList(), any(), any())).thenReturn(List.of(
            new Object[]{1L, END.minusSeconds(19), 1.0, null, null},
            new Object[]{1L, END.minusSeconds(18), 2.0, null, null},
            new Object[]{1L, END.minusSeconds(17), 3.0, null, null},
            new Object[]{1L, END.minusSeconds(17), 4.0, null, null}));
        var first = service.live("a", END.minusSeconds(3).toEpochMilli());
        var second = service.live("a", END.minusSeconds(2).toEpochMilli());
        assertEquals(END.minusSeconds(18), first.start());
        assertEquals(3, first.samples().size());
        assertEquals(END.minusSeconds(17), second.start());
        assertEquals(List.of(3.0, 4.0), second.samples().stream().map(MonitorService.Sample::cpu).toList());
        verify(metrics).liveSamples(List.of(1L), END.minusSeconds(20), END);

        when(clock.instant()).thenReturn(END.plusMillis(500));
        var third = service.live("a", END.plusMillis(300).toEpochMilli());
        assertEquals(END.plusMillis(500), third.end());
        assertEquals(END.minusMillis(14_700), third.start());
        assertTrue(third.samples().isEmpty());
        verify(metrics, times(2)).liveSamples(anyList(), any(), any());
    }

    @Test
    void expiryStartsAtQueryTimeAndMutableEntitiesAreNotShared() {
        HostMetric metric = new HostMetric();
        metric.setHostId(1L);
        metric.setCollectedAt(END);
        metric.setCpuPct(10.0);
        when(metrics.latestByHostIds(List.of(1L))).thenReturn(List.of(metric));
        when(hosts.listVisibleSummaries("a")).thenReturn(List.of(ONE));
        when(hosts.listVisibleIds("a")).thenReturn(List.of(1L));
        assertEquals(10.0, service.live("a", 0).summary().hosts().getFirst().cpu());
        metric.setCpuPct(90.0);
        service.trend("a", 1);
        when(clock.instant()).thenReturn(END.plusMillis(999));
        assertEquals(10.0, service.live("a", 0).summary().hosts().getFirst().cpu());
        assertEquals(END, service.trend("a", 1).end());
        when(clock.instant()).thenReturn(END.plusSeconds(1));
        assertEquals(90.0, service.live("a", 0).summary().hosts().getFirst().cpu());
        when(clock.instant()).thenReturn(END.plusSeconds(5));
        assertEquals(END.plusSeconds(5), service.trend("a", 1).end());
        verify(metrics, times(2)).latestByHostIds(anyList());
        verify(metrics, times(2)).fleetTrend(anyList(), any(), any(), anyInt());
    }

    @Test
    void failedOversizedAndTransactionLocalReadsAreNotPublished() {
        var reads = new MonitorReads<String, String>(clock, Duration.ofSeconds(1), 1, 1, 4,
            (key, value) -> value.length());
        assertThrows(IllegalStateException.class,
            () -> reads.get("a", 0, at -> { throw new IllegalStateException(); }));
        assertEquals("large", reads.get("a", 0, at -> "large"));
        var manager = new DataSourceTransactionManager(new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL", "sa", ""));
        new TransactionTemplate(manager).executeWithoutResult(status ->
            assertEquals("tx", reads.get("a", 0, at -> "tx")));
        assertEquals("new", reads.get("a", 0, at -> "new"));
        assertEquals("next", reads.get("b", 0, at -> "next"));
        assertEquals("a", reads.get("a", 0, at -> "a"));
    }

    @Test
    void lateArrivalDoesNotReuseAnAlreadyStaleInFlightWindow() throws Exception {
        var reads = new MonitorReads<String, String>(clock, Duration.ofSeconds(1), 1, 2, 4,
            (key, value) -> value.length());
        var started = new CountDownLatch(1);
        var joined = new CountDownLatch(1);
        when(clock.instant()).thenReturn(END).thenAnswer(invocation -> {
            joined.countDown();
            return END.plusSeconds(2);
        });
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> reads.get("a", 0, at -> {
                started.countDown();
                try {
                    assertTrue(joined.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                return "old";
            }));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertEquals("new", reads.get("a", END.plusSeconds(1).toEpochMilli(), at -> "new"));
            assertEquals("old", first.get(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void independentScopesCannotExhaustThePool() throws Exception {
        var reads = new MonitorReads<String, String>(clock, Duration.ofSeconds(1), 1, 1, 4,
            (key, value) -> value.length());
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> reads.get("a", 0, at -> {
                started.countDown();
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                return "ok";
            }));
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                var busy = assertThrows(BizException.class, () -> reads.get("b", 0, at -> "b"));
                assertEquals(503, busy.getCode());
            } finally {
                release.countDown();
            }
            assertEquals("ok", first.get(5, TimeUnit.SECONDS));
            assertEquals("b", reads.get("b", 0, at -> "b"));
        }
    }
}
