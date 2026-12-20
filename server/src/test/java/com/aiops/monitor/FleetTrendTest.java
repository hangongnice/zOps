package com.aiops.monitor;

import com.aiops.host.HostService;
import com.aiops.repo.MetricRepositories;
import com.aiops.common.BizException;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class FleetTrendTest {
    final HostService hosts = mock(HostService.class);
    final MetricRepositories.HostMetricRepo metrics = mock(MetricRepositories.HostMetricRepo.class);
    final MonitorService service = new MonitorService(hosts, metrics, null, null, null);
    @Test void noAccessOrInvalidWindowDoesNotReadMetrics() {
        assertThrows(BizException.class, () -> service.trend("viewer", 72));
        verifyNoInteractions(hosts);
        assertTrue(service.trend("viewer", 1).points().stream().allMatch(p -> p.hosts()==0 && p.cpu()==null));
        verifyNoInteractions(metrics);
    }
    @Test void filtersBeforeQueryAndRetainsMissingData() {
        when(hosts.listVisibleIds("op")).thenReturn(List.of(8L));
        when(metrics.fleetTrend(eq(List.of(8L)),any(),any(),eq(360))).thenReturn(
            List.of(new Object[]{59,0.0,55,null,1L}, new Object[]{0,0.5,null,45.1,1L}));
        var trend = service.trend("op",6);
        assertEquals(60,trend.points().size());
        assertEquals(0.0,trend.points().getFirst().cpu());
        assertNull(trend.points().get(1).mem());
        assertEquals(trend.end(),trend.points().getLast().at());
        assertEquals(1,trend.points().getLast().hosts());
        assertNull(trend.points().getLast().mem());
    }
}
