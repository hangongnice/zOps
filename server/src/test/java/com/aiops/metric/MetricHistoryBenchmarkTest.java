package com.aiops.metric;

import com.aiops.audit.AuditQueryService;
import com.aiops.host.Host;
import com.aiops.repo.MetricRepositories;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.test.util.ReflectionTestUtils;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Opt-in synthetic benchmark; results are not a database or production measurement. */
@EnabledIfSystemProperty(named = "opsmind.metrics.benchmark", matches = "true")
class MetricHistoryBenchmarkTest {
    static long gcCount() { return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(b -> Math.max(0, b.getCollectionCount())).sum(); }
    static long gcTime() { return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(b -> Math.max(0, b.getCollectionTime())).sum(); }
    static long heap() { return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(); }
    static class CountingOutput extends OutputStream {
        final long start; final AtomicLong first = new AtomicLong(-1); long bytes;
        CountingOutput(long start) { this.start = start; }
        @Override public void write(int value) { first.compareAndSet(-1, System.nanoTime()); bytes++; }
        @Override public void write(byte[] value, int off, int len) { if (len > 0) first.compareAndSet(-1, System.nanoTime()); bytes += len; }
    }

    @Test void benchmark() throws Exception {
        var repo = mock(MetricRepositories.HostMetricRepo.class);
        var service = new MetricHistoryService(repo, mock(AuditQueryService.class));
        var rows = new ArrayList<HostMetric>();
        Instant start = Instant.parse("2026-01-01T00:00:00Z");
        for (int i = 0; i < 60480; i++) {
            var m = new HostMetric(); ReflectionTestUtils.setField(m, "id", (long) i + 1);
            m.setHostId(7L); m.setCollectedAt(start.plusSeconds(i * 10L));
            m.setCpuPct((double) (i % 100)); m.setMemPct(40.0); m.setNetRxBytes((long)i * 1000); m.setNetTxBytes((long)i * 2000);
            m.setNetJson("{\"eth0\":{\"rx\":" + (i * 1000L) + ",\"tx\":" + (i * 2000L) + "}}");
            m.setDiskJson("{\"sda\":{\"r\":" + (i * 4000L) + ",\"w\":" + (i * 5000L) + ",\"rc\":" + i + ",\"wc\":" + i + "}}");
            rows.add(m);
        }
        when(repo.window(eq(7L), any(), any(), anyInt())).thenReturn(rows);
        when(repo.windowMaxId(eq(7L), any(), any())).thenReturn(60480L);
        when(repo.windowCount(eq(7L), any(), any(), anyLong())).thenReturn(60480L);
        when(repo.windowPage(eq(7L), any(), any(), anyLong(), any(), anyLong(), anyInt())).thenAnswer(inv -> {
            int from = Math.toIntExact(inv.getArgument(5)); int limit = inv.getArgument(6);
            return rows.subList(Math.min(from, rows.size()), Math.min(rows.size(), from + limit));
        });
        var host = new Host(); host.setId(7L); host.setName("synthetic");
        var q = service.normalize(start, start.plusSeconds(604800), 2000, null, null);
        var opts = service.normalizeMetrics(List.of("cpu", "disk", "network"), null, null);
        var expectedPoints = MetricHistoryService.downsample(service.points(rows, q), q.maxPoints());
        if (!expectedPoints.equals(service.series(host, q).points())) throw new AssertionError("60480-point curve mismatch");
        System.out.println("METRIC_CURVE_MATCH rows=60480 points=" + expectedPoints.size()
            + " min_cpu=" + expectedPoints.stream().map(MetricHistoryService.Point::cpu).min(Double::compare).orElseThrow()
            + " max_cpu=" + expectedPoints.stream().map(MetricHistoryService.Point::cpu).max(Double::compare).orElseThrow());
        expectedPoints = null;
        Method prepare = null, writePaged = null;
        try {
            prepare = service.getClass().getMethod("prepareExport", Host.class, MetricHistoryService.Query.class);
            var snapshotClass = Class.forName("com.aiops.metric.MetricHistoryService$Snapshot");
            writePaged = service.getClass().getMethod("writePaged", Host.class, MetricHistoryService.Query.class,
                MetricHistoryService.ExportOptions.class, MetricHistoryService.Format.class, snapshotClass, OutputStream.class);
        } catch (ReflectiveOperationException absent) { /* baseline */ }
        final Method prepareMethod = prepare, pagedMethod = writePaged;
        String variant = pagedMethod == null ? "baseline" : "paged";
        for (String kind : List.of("series", "JSON", "CSV", "XLSX")) {
            for (int parallel : new int[]{1, 2, 4}) {
                System.gc(); Thread.sleep(100);
                long beforeGc = gcCount(), beforeGcMs = gcTime();
                long initialHeap = heap(); var peak = new AtomicLong(initialHeap);
                var running = new java.util.concurrent.atomic.AtomicBoolean(true);
                var sampler = new Thread(() -> { while (running.get()) { peak.accumulateAndGet(heap(), Math::max); try { Thread.sleep(10); } catch (InterruptedException e) { return; } } });
                sampler.setDaemon(true); sampler.start();
                var pool = Executors.newFixedThreadPool(parallel);
                long begin = System.nanoTime();
                var jobs = new ArrayList<Future<long[]>>();
                for (int i = 0; i < parallel; i++) jobs.add(pool.submit(() -> {
                    long started = System.nanoTime();
                    if ("series".equals(kind)) {
                        var result = service.series(host, q);
                        if (result.points().size() != 2000) throw new AssertionError("point count");
                        return new long[]{-1, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started), result.points().size()};
                    }
                    var output = new CountingOutput(started);
                    var f = MetricHistoryService.Format.valueOf(kind);
                    if (pagedMethod == null) service.write(rows, host, q, opts, f, output);
                    else { Object snapshot = prepareMethod.invoke(service, host, q); pagedMethod.invoke(service, host, q, opts, f, snapshot, output); }
                    return new long[]{output.first.get() < 0 ? -1 : TimeUnit.NANOSECONDS.toMillis(output.first.get() - started), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started), output.bytes};
                }));
                var values = new ArrayList<String>();
                for (var job : jobs) values.add(java.util.Arrays.toString(job.get()));
                long wall = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);
                pool.shutdown(); running.set(false); sampler.join();
                System.out.println("METRIC_BENCH variant=" + variant + " kind=" + kind + " concurrency=" + parallel
                    + " wall_ms=" + wall + " heap_start=" + initialHeap + " heap_peak=" + peak.get()
                    + " gc_count=" + (gcCount() - beforeGc) + " gc_ms=" + (gcTime() - beforeGcMs)
                    + " jobs=[first_byte_ms,total_ms,bytes_or_points]" + values);
            }
        }
    }
}
