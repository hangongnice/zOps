package com.aiops.metric;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

/** 指标抽稀必须保留最新点，并按真实时间顺序取点（R14）。 */
class MetricControllerDownsampleTest {

    @Test
    void downsampleToTwoKeepsFirstAndLast() {
        List<HostMetric> rows = rows(1000, 60);

        List<HostMetric> out = MetricController.downsample(rows, 2);

        assertEquals(2, out.size());
        assertSame(rows.get(0), out.get(0));
        assertSame(rows.get(999), out.get(1), "最新点不能被抽稀丢掉");
    }

    @Test
    void downsampleTo480KeepsLastAndStaysOrdered() {
        List<HostMetric> rows = rows(1000, 30);

        List<HostMetric> out = MetricController.downsample(rows, 480);

        assertEquals(480, out.size());
        assertSame(rows.get(999), out.get(out.size() - 1));
        Instant previous = null;
        for (HostMetric m : out) {
            if (previous != null) {
                assertFalse(m.getCollectedAt().isBefore(previous), "抽稀结果必须保持时间顺序");
            }
            previous = m.getCollectedAt();
        }
    }

    @Test
    void smallSeriesIsReturnedUnchanged() {
        List<HostMetric> rows = rows(5, 60);
        assertEquals(rows, MetricController.downsample(rows, 480));
        assertEquals(rows, MetricController.downsample(rows, 5));
    }

    @Test
    void downsamplePointsKeepsLatestPoint() {
        List<MetricController.Point> points = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            points.add(new MetricController.Point(Instant.ofEpochSecond(i).toString(),
                (double) i, null, null, null, null, null));
        }

        List<MetricController.Point> out = MetricController.downsamplePoints(points, 2);

        assertEquals(2, out.size());
        assertEquals(points.get(0), out.get(0));
        assertEquals(points.get(999), out.get(1));
    }

    private static List<HostMetric> rows(int count, int stepSeconds) {
        Instant start = Instant.parse("2026-11-09T00:00:00Z");
        List<HostMetric> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            HostMetric m = new HostMetric();
            m.setHostId(1L);
            m.setCollectedAt(start.plusSeconds((long) i * stepSeconds));
            m.setCpuPct((double) i);
            out.add(m);
        }
        return out;
    }
}
