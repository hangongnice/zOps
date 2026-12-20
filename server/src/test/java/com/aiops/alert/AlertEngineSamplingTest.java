package com.aiops.alert;

import com.aiops.host.Host;
import com.aiops.metric.HostMetric;
import com.aiops.metric.MetricSettingsService;
import com.aiops.repo.AlertRepositories;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.MetricRepositories;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AlertEngineSamplingTest {
    private final AlertRepositories.AlertRuleRepo rules = mock(AlertRepositories.AlertRuleRepo.class);
    private final AlertRepositories.OpsAlertRepo alerts = mock(AlertRepositories.OpsAlertRepo.class);
    private final MetricRepositories.HostMetricRepo metrics = mock(MetricRepositories.HostMetricRepo.class);
    private final HostRepositories.HostRepo hosts = mock(HostRepositories.HostRepo.class);
    private final MetricSettingsService settings = mock(MetricSettingsService.class);
    private final AlertNotifier notifier = mock(AlertNotifier.class);
    private final AlertEngine engine = new AlertEngine(rules, alerts, metrics, hosts, notifier, settings);

    @Test void threeFailedProbesNotifyOnceAndOneSuccessRecoversOnce() {
        Host host = new Host(); host.setId(12L); host.setCreatedBy("owner"); host.setName("test");
        var config = mock(com.aiops.config.SystemConfigService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(engine, "config", config);
        when(settings.get(12L)).thenReturn(new MetricSettingsService.Settings(true, 7, 60, "all", "all"));
        var fail = new com.aiops.host.HostService.ProbeResult(host, false);
        var ok = new com.aiops.host.HostService.ProbeResult(host, true);
        engine.onProbe(fail); engine.onProbe(ok); engine.onProbe(fail); engine.onProbe(fail);
        verifyNoInteractions(notifier);
        engine.onProbe(fail); engine.onProbe(fail);
        var opened = org.mockito.ArgumentCaptor.forClass(OpsAlert.class);
        verify(alerts).save(opened.capture());
        org.springframework.test.util.ReflectionTestUtils.setField(opened.getValue(), "id", 22L);
        when(alerts.findFirstByRuleIdAndHostIdAndStatusNotOrderByIdDesc(0L, 12L, "resolved"))
            .thenReturn(Optional.of(opened.getValue()));
        engine.onProbe(ok); engine.onProbe(ok);
        org.junit.jupiter.api.Assertions.assertEquals("resolved", opened.getValue().getStatus());
        verify(notifier).deliverScoped(contains("连续探测失败"), anyString(), eq(12L), eq("owner"), isNull(), eq(false), isNull());
        verify(notifier).deliverScoped(contains("已恢复"), anyString(), eq(12L), eq("owner"), isNull(), eq(false), eq(22L));
        when(settings.get(12L)).thenReturn(new MetricSettingsService.Settings(false, 7, 60, "all", "all"));
        engine.onProbe(fail); engine.onProbe(fail); engine.onProbe(fail);
        org.junit.jupiter.api.Assertions.assertEquals(0, host.probeFailures());
        verifyNoMoreInteractions(notifier);
    }

    private void evaluateWithGap(long seconds) {
        Host host = new Host(); host.setId(1L); host.setName("sample");
        AlertRule rule = new AlertRule(); rule.setId(1L); rule.setName("cpu");
        rule.setMetric("cpu"); rule.setComparator("gt"); rule.setThreshold(50.0);
        rule.setDurationCount(2); rule.setScope("all");
        HostMetric current = point(Instant.now());
        when(hosts.lockById(1L)).thenReturn(Optional.of(host));
        when(rules.findByEnabledOrderByIdAsc(1)).thenReturn(List.of(rule));
        when(metrics.recent(1L, 2)).thenReturn(List.of(current, point(current.getCollectedAt().minusSeconds(seconds))));
        when(settings.get(1L)).thenReturn(new MetricSettingsService.Settings(true, 7, 600, "all", "all"));
        engine.evaluate(host, current);
    }
    private HostMetric point(Instant time) {
        HostMetric metric = new HostMetric(); metric.setHostId(1L); metric.setCollectedAt(time); metric.setCpuPct(95.0); return metric;
    }
    @Test void tenMinuteSamplingCanConfirmConsecutiveBreaches() {
        evaluateWithGap(600);
        verify(alerts).save(any(OpsAlert.class));
    }
    @Test void dayLongGapStillCannotCountAsConsecutive() {
        evaluateWithGap(86400);
        verify(alerts, never()).save(any());
    }
}
