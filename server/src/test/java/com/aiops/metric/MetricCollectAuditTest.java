package com.aiops.metric;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.MetricRepositories;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 手动指标采集的最小审计与并发准入（R16/R17）。
 *
 * <p>手动采集是用户触发的只读 SSH 入口，必须留下 owner/主机/类别/结果/耗时；
 * 后台每分钟的批量采集不逐条写审计。同主机已有读取任务时手动入口直接 429，
 * 不能把并发冲突伪装成「采不到数据」。
 */
@ExtendWith(MockitoExtension.class)
class MetricCollectAuditTest {

    private static final Long HOST_ID = 21L;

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
        "   eth0: 1000 10 0 0 0 0 0 0 2000 20 0 0 0 0 0 0");

    @Mock HostRepositories.HostRepo hostRepo;
    @Mock MetricRepositories.HostMetricRepo metricRepo;
    @Mock HostService hostService;
    @Mock SshExecutor ssh;
    @Mock SystemConfigService config;
    @Mock com.aiops.alert.AlertEngine alertEngine;
    @Mock AuditQueryService audit;

    private SshReadGate gate;
    private MetricCollectService service;
    private Host host;

    @BeforeEach
    void setUp() {
        gate = new SshReadGate(4);
        service = new MetricCollectService(hostRepo, metricRepo, hostService, ssh, gate,
            config, alertEngine, audit);

        host = new Host();
        host.setHostKeyFp("SHA256:" + "A".repeat(43));
        host.setId(HOST_ID);
        host.setName("metric-target");
        host.setHost("127.0.0.1");
        host.setPort(22);
        host.setUsername("tester");
        host.setPasswordEnc("enc");
        host.setCreatedBy("alice");

        lenient().when(hostService.require(HOST_ID)).thenReturn(host);
        lenient().when(hostService.decryptPassword(any(Host.class))).thenReturn("pw");
        lenient().when(metricRepo.save(any(HostMetric.class)))
            .thenAnswer(inv -> inv.getArgument(0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "@@LOAD\nNaN Infinity -Infinity", "@@DISK\nNaN%", "@@CPU1\n@@MEM\n@@LOAD\ninvalid", "@@CPUMODEL\nmodel\n@@CPUCORES\n4"})
    void emptySuccessfulOutputIsNotAnObservation(String output) {
        when(ssh.exec(any(), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(0, output, "", 10, false, null));
        assertNull(service.collectNow(HOST_ID, "alice"));
        verify(metricRepo, never()).save(any());
        verify(alertEngine, never()).evaluate(any(), any());
        verify(audit).recordForHost(eq(host), eq("alice"), eq("主机指标采集"),
            eq(CommandAudit.SOURCE_HOSTINFO), eq(false), eq("未采集到指标"),
            isNull(), isNull(), isNull(), anyLong());
    }

    @Test
    void partialMemoryKeepsMissingFieldsDistinctFromZero() {
        when(ssh.exec(any(), anyString(), anyString(), anyInt())).thenReturn(
            new SshExecutor.SshExecResult(0, "@@MEM\nMemTotal: 100 kB", "", 10, false, null),
            new SshExecutor.SshExecResult(0, "@@MEM\nMemAvailable: 20 kB", "", 10, false, null),
            new SshExecutor.SshExecResult(0, "@@MEM\nMemTotal: 100 kB\nMemAvailable: 0 kB\nSwapTotal: 10 kB", "", 10, false, null));
        HostMetric total = service.collectNow(HOST_ID, "alice");
        assertEquals(102400L, total.getMemTotalBytes());
        assertNull(total.getMemAvailableBytes());
        assertNull(total.getMemUsedBytes());
        assertNull(total.getSwapTotalBytes());
        assertNull(total.getMemPct());
        HostMetric available = service.collectNow(HOST_ID, "alice");
        assertEquals(20480L, available.getMemAvailableBytes());
        assertNull(available.getMemTotalBytes());
        assertNull(available.getMemUsedBytes());
        HostMetric zero = service.collectNow(HOST_ID, "alice");
        assertEquals(0L, zero.getMemAvailableBytes());
        assertEquals(102400L, zero.getMemUsedBytes());
        assertEquals(100.0, zero.getMemPct());
        assertNull(zero.getSwapUsedBytes());
    }

    @Test
    void networkCountersAloneAreAnObservationEvenAtZero() {
        when(ssh.exec(any(), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(0, "@@NET\neth0: 0 0 0 0 0 0 0 0 0 0", "", 10, false, null));
        HostMetric saved = service.collectNow(HOST_ID, "alice");
        assertEquals(0L, saved.getNetRxBytes());
        assertEquals(0L, saved.getNetTxBytes());
        assertNull(saved.getLoad1());
        verify(metricRepo).save(saved);
    }

    @Test
    void zeroLoadAloneIsAnObservation() {
        when(ssh.exec(any(), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(0, "@@LOAD\n0.00", "", 10, false, null));
        HostMetric saved = service.collectNow(HOST_ID, "alice");
        assertEquals(0.0, saved.getLoad1());
        assertNull(saved.getCpuPct());
        verify(metricRepo).save(saved);
        verify(alertEngine).evaluate(host, saved);
    }

    @Test
    void collectNow_writesMinimalAuditMetadata() {
        when(ssh.exec(any(Host.class), eq("pw"), eq(MetricCollectService.COLLECT_COMMAND), eq(30)))
            .thenReturn(new SshExecutor.SshExecResult(0, SAMPLE, "", 25, false, null));

        HostMetric saved = service.collectNow(HOST_ID, "bob");

        assertNotNull(saved);
        // 记录真实操作者 bob，不能归到主机创建人 alice。
        verify(audit).recordForHost(org.mockito.ArgumentMatchers.argThat(h -> HOST_ID.equals(h.getId())), eq("bob"), eq("主机指标采集"),
            eq(CommandAudit.SOURCE_HOSTINFO), eq(true), isNull(), isNull(), isNull(), isNull(),
            anyLong());
    }

    @Test
    void collectNow_whenNothingIsCollected_recordsFailureWithoutRawOutput() {
        when(ssh.exec(any(Host.class), eq("pw"), eq(MetricCollectService.COLLECT_COMMAND), eq(30)))
            .thenReturn(SshExecutor.SshExecResult.failed("连接失败", 10, false));

        HostMetric saved = service.collectNow(HOST_ID, "alice");

        assertNull(saved);
        verify(audit).recordForHost(org.mockito.ArgumentMatchers.argThat(h -> HOST_ID.equals(h.getId())), eq("alice"), eq("主机指标采集"),
            eq(CommandAudit.SOURCE_HOSTINFO), eq(false), eq("未采集到指标"),
            isNull(), isNull(), isNull(), anyLong());
    }

    @Test
    void collectNow_whenHostIsAlreadyBeingRead_returns429WithoutSshOrAudit() {
        try (SshReadGate.Permit held = gate.acquire(HOST_ID)) {
            BizException e = assertThrows(BizException.class, () -> service.collectNow(HOST_ID, "alice"));

            assertEquals(429, e.getCode());
            verify(ssh, never()).exec(any(), anyString(), anyString(), anyInt());
            verify(audit, never()).recordForHost(any(Host.class), anyString(), anyString(), anyString(),
                anyBoolean(), any(), any(), any(), any(), anyLong());
        }
    }

    @Test
    void collectAll_doesNotWriteOneAuditPerHost() {
        when(hostRepo.findAll()).thenReturn(List.of(host));
        when(ssh.exec(any(Host.class), eq("pw"), eq(MetricCollectService.COLLECT_COMMAND), eq(30)))
            .thenReturn(new SshExecutor.SshExecResult(0, SAMPLE, "", 25, false, null));

        assertEquals(1, service.collectAll());

        verify(audit, never()).recordForHost(any(Host.class), anyString(), anyString(), anyString(),
            anyBoolean(), any(), any(), any(), any(), anyLong());
    }
}
