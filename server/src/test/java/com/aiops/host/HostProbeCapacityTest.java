package com.aiops.host;

import com.aiops.alert.AlertEngine;
import com.aiops.audit.AuditQueryService;
import com.aiops.config.SystemConfigService;
import com.aiops.metric.HostMetric;
import com.aiops.metric.MetricCollectService;
import com.aiops.metric.MetricSettingsService;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.MetricRepositories;
import com.aiops.repo.NoticeRepositories;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 同时驱动两个真实调度器和采样解析过程。只模拟 SSH、凭据、告警和存储，所有 ID 均为合成数据。
 * 慢速回放示例：-Dtest=HostProbeCapacityTest -Dpoll.hosts=2000 -Dpoll.metric-ms=1100
 * -Dpoll.probe-ms=100 -Dpoll.metric-spread-ms=45000 -Dpoll.probe-spread-ms=30000
 */
class HostProbeCapacityTest {
    private static final String SAMPLE = """
        @@CPU1
        cpu  100 0 200 700 0 0 0 0
        @@CPU2
        cpu  110 0 210 780 0 0 0 0
        @@MEM
        MemTotal: 1024 kB
        MemAvailable: 512 kB
        @@LOAD
        1.20 1.10 1.00 1/10 123
        """;

    private final int count = Integer.getInteger("poll.hosts", 1000);
    private final int metricMs = Integer.getInteger("poll.metric-ms", 12);
    private final int probeMs = Integer.getInteger("poll.probe-ms", 4);
    private final Map<Long, Long> metrics = new ConcurrentHashMap<>();
    private final Map<Long, Long> probes = new ConcurrentHashMap<>();
    private final CountDownLatch completed = new CountDownLatch(count * 2);
    private final Set<Long> active = ConcurrentHashMap.newKeySet();
    private final AtomicInteger peak = new AtomicInteger();
    private final AtomicInteger conflicts = new AtomicInteger();
    private final AtomicInteger invalid = new AtomicInteger();
    private long started;

    @Test
    void coversEveryHostWithInteractiveSlotsOccupied() throws Exception {
        var gate = new SshReadGate(80, 0, 12, 56, 12);
        var hosts = mock(HostRepositories.HostRepo.class);
        var samples = mock(MetricRepositories.HostMetricRepo.class);
        var service = mock(HostService.class);
        var ssh = mock(SshExecutor.class);
        var config = mock(SystemConfigService.class);
        var audit = mock(AuditQueryService.class);
        var collector = new MetricCollectService(hosts, samples, service, ssh, gate, config, mock(AlertEngine.class), audit);
        var checker = new HostProbeService(hosts, service, ssh, gate, config, audit);
        collector.setSettings(new MetricSettingsService(config, samples, mock(NoticeRepositories.SysConfigRepo.class), 60_000));
        ReflectionTestUtils.setField(collector, "startupSpreadMs", Long.getLong("poll.metric-spread-ms", 500L));
        ReflectionTestUtils.setField(checker, "startupSpreadMs", Long.getLong("poll.probe-spread-ms", 350L));

        List<Object[]> ids = LongStream.rangeClosed(1, count).mapToObj(id -> new Object[]{id, "host-" + id}).toList();
        when(hosts.idAndName()).thenReturn(ids);
        when(hosts.findById(anyLong())).thenAnswer(call -> {
            Host host = new Host();
            host.setId(call.getArgument(0));
            return Optional.of(host);
        });
        when(service.decryptPassword(any())).thenReturn("synthetic");
        when(ssh.exec(any(), eq("synthetic"), contains("sleep 1"), eq(30))).thenAnswer(call -> {
            simulate(call.getArgument(0), metricMs);
            return new SshExecutor.SshExecResult(0, SAMPLE, "", metricMs, false, null);
        });
        when(ssh.testConnect(any(), eq("synthetic"))).thenAnswer(call -> {
            simulate(call.getArgument(0), probeMs);
            return new SshExecutor.SshConnectResult(true, null, null, null, null, probeMs, null);
        });
        when(samples.save(any(HostMetric.class))).thenAnswer(call -> {
            HostMetric m = call.getArgument(0);
            if (!Double.valueOf(20.0).equals(m.getCpuPct()) || m.getCollectedAt() == null) invalid.incrementAndGet();
            record(metrics, m.getHostId());
            return m;
        });
        doAnswer(call -> {
            record(probes, call.getArgument(0));
            return null;
        }).when(service).recordProbe(anyLong(), eq(true), isNull());

        var interactive = new ArrayList<SshReadGate.Permit>();
        try {
            for (long id = -12; id < 0; id++) interactive.add(gate.acquire(id));
            started = System.nanoTime();
            collector.refreshSchedule();
            checker.refreshSchedule();
            assertTrue(completed.await(90, TimeUnit.SECONDS),
                () -> "samples=" + metrics.size() + ", probes=" + probes.size());
            assertEquals(count, metrics.size());
            assertEquals(count, probes.size());
            assertEquals(0, invalid.get(), "必须解析并保存真实命令格式中的 CPU 值");
            assertEquals(0, conflicts.get(), "同主机不能同时执行采样和探活");
            assertTrue(peak.get() <= 68);
            report("metric", metricMs, metrics);
            report("probe", probeMs, probes);
            System.out.println("synthetic peak concurrent SSH=" + peak.get() + ", interactive holds=12");
        } finally {
            checker.shutdown();
            ReflectionTestUtils.invokeMethod(collector, "shutdown");
            interactive.forEach(SshReadGate.Permit::close);
        }
        assertTrue(active.isEmpty());
        verify(hosts, never()).findAll();
        verify(config).all();
    }

    private void simulate(Host host, int millis) throws InterruptedException {
        if (!active.add(host.getId())) conflicts.incrementAndGet();
        peak.accumulateAndGet(active.size(), Math::max);
        try { Thread.sleep(millis); }
        finally { active.remove(host.getId()); }
    }

    private void record(Map<Long, Long> times, long id) {
        if (times.putIfAbsent(id, System.nanoTime() - started) == null) completed.countDown();
    }

    private void report(String kind, int sleep, Map<Long, Long> times) {
        long[] sorted = times.values().stream().mapToLong(Long::longValue).sorted().toArray();
        long max = sorted[count - 1];
        System.out.printf(Locale.ROOT,
            "synthetic %s delay=%dms coverage=%d/%d first-completion p50=%.1fms p95=%.1fms max=%.1fms throughput=%.2f/s%n",
            kind, sleep, sorted.length, count, sorted[(count - 1) / 2] / 1e6,
            sorted[(int) Math.ceil(count * 0.95) - 1] / 1e6, max / 1e6, count * 1e9 / max);
    }
}
