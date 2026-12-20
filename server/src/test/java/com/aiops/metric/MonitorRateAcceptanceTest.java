package com.aiops.metric;

import com.aiops.audit.AuditQueryService;
import com.aiops.repo.MetricRepositories;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;

/** 独立验收：增删设备及单个计数器重置不得伪造吞吐曲线。 */
class MonitorRateAcceptanceTest {
    private final MetricHistoryService service = new MetricHistoryService(
        mock(MetricRepositories.HostMetricRepo.class), mock(AuditQueryService.class));
    private final Instant start = Instant.parse("2026-11-16T00:00:00Z");

    private HostMetric sample(int seconds, String net, long rx, String disk, long read) {
        HostMetric m = new HostMetric();
        m.setHostId(1L);
        m.setCollectedAt(start.plusSeconds(seconds));
        m.setNetJson(net);
        m.setNetRxBytes(rx);
        m.setNetTxBytes(rx);
        m.setDiskJson(disk);
        m.setDiskReadBytes(read);
        m.setDiskWriteBytes(read);
        return m;
    }

    private MetricHistoryService.Point latest(HostMetric a, HostMetric b, String disk, String nic) {
        return service.points(List.of(a, b), new MetricHistoryService.Query(
            start, start.plusSeconds(60), 720, disk, nic)).get(1);
    }

    @Test void aggregateDoesNotTreatNewDeviceCountersAsNewTraffic() {
        HostMetric a = sample(0, "{\"eth0\":{\"rx\":100,\"tx\":100}}", 100,
            "{\"sda\":{\"rb\":1000,\"wb\":1000}}", 1000);
        HostMetric b = sample(10,
            "{\"eth0\":{\"rx\":100,\"tx\":100},\"eth1\":{\"rx\":9900,\"tx\":9900}}", 10000,
            "{\"sda\":{\"rb\":1000,\"wb\":1000},\"sdb\":{\"rb\":9000,\"wb\":9000}}", 10000);
        var point = latest(a, b, "all", "all");
        assertNull(point.rxRate(), "新网卡过去的累计字节不是本轮流量");
        assertNull(point.txRate());
        assertNull(point.diskReadRate(), "新磁盘过去的累计读写不是本轮 I/O");
        assertNull(point.diskWriteRate());
    }

    @Test void selectedDeviceSurvivesUnrelatedDeviceChanges() {
        HostMetric a = sample(0, "{\"eth0\":{\"rx\":100,\"tx\":100}}", 100,
            "{\"sda\":{\"rb\":1000,\"wb\":1000}}", 1000);
        HostMetric b = sample(10,
            "{\"eth0\":{\"rx\":200,\"tx\":200},\"eth1\":{\"rx\":9900,\"tx\":9900}}", 10100,
            "{\"sda\":{\"rb\":1500,\"wb\":1500},\"sdb\":{\"rb\":9000,\"wb\":9000}}", 10500);
        var point = latest(a, b, "sda", "eth0");
        assertEquals(10.0, point.rxRate());
        assertEquals(50.0, point.diskReadRate());
    }

    @Test void aggregateCannotHideOneResetBehindAnotherDevicesGrowth() {
        HostMetric a = sample(0,
            "{\"eth0\":{\"rx\":1000,\"tx\":1000},\"eth1\":{\"rx\":0,\"tx\":0}}", 1000,
            "{\"sda\":{\"rb\":1000,\"wb\":1000},\"sdb\":{\"rb\":0,\"wb\":0}}", 1000);
        HostMetric b = sample(10,
            "{\"eth0\":{\"rx\":0,\"tx\":0},\"eth1\":{\"rx\":2000,\"tx\":2000}}", 2000,
            "{\"sda\":{\"rb\":0,\"wb\":0},\"sdb\":{\"rb\":2000,\"wb\":2000}}", 2000);
        var point = latest(a, b, "all", "all");
        assertNull(point.rxRate());
        assertNull(point.diskReadRate());
    }
}
