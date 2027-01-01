package com.aiops.metric;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MetricRatePropertyTest {
    private final MetricHistoryService service = new MetricHistoryService(null, null);
    private static HostMetric row(int second, long rx, long other) {
        var m = new HostMetric();
        m.setCollectedAt(Instant.EPOCH.plusSeconds(second));
        m.setNetJson(MetricSnapshots.netJson(Map.of("x", new long[]{rx, 0}, "y", new long[]{other, 0})));
        return m;
    }

    private static String nic(String name, long rx, String tx) {
        return name + ": " + rx + " 0 0 0 0 0 0 0 " + tx;
    }

    @Test void corruptedLinesCannotContributeOnlyOneCounter() {
        for (int i = 1; i <= 256; i++) {
            var valid = nic("eth0", 2, "3");
            for (var invalid : List.of(nic("eth1", i, "invalid"), nic("eth2", -i, "7"), nic("eth3", i, "-5"))) {
                for (var lines : List.of(List.of(invalid, valid), List.of(valid, invalid))) {
                    assertArrayEquals(new long[]{2, 3}, MetricCollectService.netBytes(lines));
                }
            }
        }
    }

    @Test void onlyTheExactLoopbackNameIsIgnoredAndAggregateIsNotLimitedToSnapshotSize() {
        var lines = new java.util.ArrayList<>(List.of(nic("lo", 100, "100")));
        for (int i = 1; i <= 128; i++) {
            lines.add(nic("local" + i, i, "1"));
            assertArrayEquals(new long[]{(long) i * (i + 1) / 2, i}, MetricCollectService.netBytes(lines));
            assertEquals(Math.min(i, MetricDeviceParsers.MAX_DEVICES), MetricDeviceParsers.netCounters(lines).size());
        }
    }

    @Test void countsOutsideTheStorageRangeDoNotWrapAround() {
        for (long extra : List.of(1L, 2L, 10L, 99999L)) {
            assertNull(MetricCollectService.netBytes(List.of(nic("a", Long.MAX_VALUE, "1"), nic("b", extra, "2"))));
            assertNull(MetricDeviceParsers.diskTotals(Map.of("a", new long[]{Long.MAX_VALUE, 0, 0, 0},
                "b", new long[]{extra, 0, 0, 0})));
            var sectors = Long.MAX_VALUE / 512 + extra;
            assertTrue(MetricDeviceParsers.diskCounters(List.of("8 0 sda 1 0 " + sectors + " 0 1 0 0"), List.of("sda")).isEmpty());
        }
    }

    @Test void nonnegativeDeltasDoNotWrapOrSaturateAtTheCentRoundingBoundary() {
        var random = new Random(20261215);
        for (int i = 0; i < 256; i++) {
            long x = Long.MAX_VALUE - random.nextInt(1_000_000);
            long y = i % 2 == 0 ? x : 0L;
            int seconds = 1 + random.nextInt(60);
            var pair = List.of(row(0, 0, 0), row(seconds, x, y));
            for (String net : List.of("all", "x")) {
                var query = service.normalize(Instant.EPOCH, Instant.EPOCH.plusSeconds(61), 2, null,
                        net.equals("all") ? null : net);
                double expected = ((double) x + (net.equals("all") ? y : 0)) / seconds;
                assertEquals(expected, service.points(pair, query).getLast().rxRate(), Math.ulp(expected) * 2,
                        net + " seed=20261215 step=" + i);
            }
        }
    }

    @Test void equalDeviceCountsCannotHideAReplacement() {
        var first = row(0, 10, 20);
        var next = row(10, 20, 30);
        next.setNetJson(MetricSnapshots.netJson(Map.of("x", new long[]{20, 0}, "z", new long[]{30, 0})));
        var query = service.normalize(Instant.EPOCH, Instant.EPOCH.plusSeconds(11), 2, null, null);
        var last = service.points(List.of(first, next), query).getLast();
        assertNull(last.rxRate());
        assertNull(last.txRate());
    }

    @Test void resetOnlyInvalidatesAffectedSeriesAndIntervalsMustBePositive() {
        var random = new Random(942);
        var all = service.normalize(Instant.EPOCH, Instant.EPOCH.plusSeconds(121), 2, null, null);
        var single = service.normalize(all.start(), all.end(), 2, null, "x");
        for (int i = 0; i < 512; i++) {
            int elapsed = random.nextInt(122) - 1, delta = random.nextInt(100000);
            var rows = List.of(row(0, 5, 10), row(elapsed, 5 + delta, 9));
            assertNull(service.points(rows, all).getLast().rxRate());
            Double actual = service.points(rows, single).getLast().rxRate();
            if (elapsed <= 0) assertNull(actual);
            else assertEquals(Math.round(delta / (double) elapsed * 100) / 100.0, actual);
        }
    }
}
