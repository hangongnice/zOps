package com.aiops.host;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.repo.HostRepositories;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 手动探测入口的行为回归（R17）。
 *
 * <p>用真实的 {@link SshReadGate}：此前 probeOne 先 acquire 再调用后台 probe，
 * probe 内部的 tryAcquire 必然拿不到同一主机的许可，结果正常主机被误报离线。
 * 这里验证三件事：正常探测只建连一次且许可会释放；失败返回本次落库的错误与时间；
 * 同主机已有读取任务时手动入口返回 429，后台则跳过且不写离线。
 */
@ExtendWith(MockitoExtension.class)
class HostProbeServiceTest {

    private static final Long HOST_ID = 11L;
    private static final Instant OLD_TIME = Instant.parse("2026-01-01T00:00:00Z");
    private static final String OLD_ERROR = "上一次探测留下的旧错误";

    @Mock HostRepositories.HostRepo repo;
    @Mock HostService hostService;
    @Mock SshExecutor ssh;
    @Mock SystemConfigService config;
    @Mock AuditQueryService audit;

    private SshReadGate gate;
    private HostProbeService service;
    private Host stale;
    private Host fresh;
    private final AtomicInteger requireCalls = new AtomicInteger();
    private volatile Instant recordedAt;

    @BeforeEach
    void setUp() {
        gate = new SshReadGate(4);
        service = new HostProbeService(repo, hostService, ssh, gate, config, audit);

        // 第一次 require 给「探测前」的旧实体；recordProbe 更新的是另一份实体，
        // 再 require 才能拿到本次结果 —— 与 JPA 事务结束后实体已分离的行为一致。
        stale = host();
        stale.setStatus(Host.STATUS_OFFLINE);
        stale.setLastCheckAt(OLD_TIME);
        stale.setLastCheckError(OLD_ERROR);
        fresh = host();

        lenient().when(hostService.require(HOST_ID))
            .thenAnswer(inv -> requireCalls.getAndIncrement() == 0 ? stale : fresh);
        lenient().when(hostService.decryptPassword(any(Host.class))).thenReturn("pw");
        lenient().doAnswer(inv -> {
            boolean online = inv.getArgument(1);
            String error = inv.getArgument(2);
            recordedAt = Instant.now();
            fresh.setStatus(online ? Host.STATUS_ONLINE : Host.STATUS_OFFLINE);
            fresh.setLastCheckAt(recordedAt);
            fresh.setLastCheckError(online ? null : error);
            return null;
        }).when(hostService).recordProbe(eq(HOST_ID), anyBoolean(), any());
    }

    @Test
    void occupiedClusterLeaseSkipsProbeAndReleasedLeasePermitsTheNextOne() {
        var db = new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:h2:mem:probe_"
            + java.util.UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var nodes = new com.aiops.config.TestClusterLeases(db, new org.springframework.jdbc.support.JdbcTransactionManager(db));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "leases", nodes.second);
        when(repo.findAll()).thenReturn(List.of(stale));
        when(ssh.testConnect(any(Host.class), eq("pw"))).thenReturn(connected());
        var held = nodes.first.reserveWork("host:probe:" + HOST_ID).orElseThrow();
        try {
            assertEquals(0, service.probeAll());
            verify(ssh, never()).testConnect(any(), anyString());
            verify(hostService, never()).recordProbe(anyLong(), anyBoolean(), any());
        } finally {
            nodes.first.releaseWork(held);
        }
        assertEquals(1, service.probeAll());
        verify(hostService).recordProbe(HOST_ID, true, null);
    }

    @org.junit.jupiter.api.AfterEach
    void closeScheduler() {
        service.shutdown();
    }

    @Test
    void probeOne_sshSuccess_isOnlineAndPermitIsReleasedForNextCall() {
        when(ssh.testConnect(any(Host.class), eq("pw"))).thenReturn(connected());

        Map<String, Object> first = service.probeOne(HOST_ID, "operator");
        Map<String, Object> second = service.probeOne(HOST_ID, "operator");

        assertEquals(true, first.get("online"));
        assertEquals("", first.get("error"), "成功探测不能把错误返回成字面量 null");
        assertEquals(true, second.get("online"), "第一次探测必须已释放许可，第二次仍能成功");
        assertEquals("", second.get("error"));
        assertTrue(Instant.parse((String) first.get("checkedAt")).isAfter(OLD_TIME),
            "checkedAt 应是本次时间，而不是旧实体上的时间");

        verify(ssh, times(2)).testConnect(any(Host.class), eq("pw"));
        verify(hostService, times(2)).recordProbe(eq(HOST_ID), eq(true), isNull());
    }

    @Test
    void probeOne_sshFailure_returnsThisRunErrorAndTimeNotStaleHostData() {
        when(ssh.testConnect(any(Host.class), eq("pw")))
            .thenReturn(SshExecutor.SshConnectResult.failed("认证失败：凭据已失效", 34));

        Map<String, Object> result = service.probeOne(HOST_ID, "operator");

        assertEquals(false, result.get("online"));
        assertEquals("认证失败：凭据已失效", result.get("error"),
            "必须返回本次 SSH 失败原因，而不是旧实体上的错误");
        assertNotEquals(OLD_ERROR, result.get("error"));
        assertEquals(recordedAt.toString(), result.get("checkedAt"));
        assertNotEquals(OLD_TIME.toString(), result.get("checkedAt"));

        verify(hostService).recordProbe(HOST_ID, false, "认证失败：凭据已失效");
    }

    @Test
    void probeOne_brokenCredential_reportsHintWithoutOpeningSsh() {
        when(hostService.decryptPassword(any(Host.class))).thenReturn(null);

        Map<String, Object> result = service.probeOne(HOST_ID, "operator");

        assertEquals(false, result.get("online"));
        assertEquals(HostService.CREDENTIAL_BROKEN_HINT, result.get("error"));
        assertEquals(recordedAt.toString(), result.get("checkedAt"));
        verify(ssh, never()).testConnect(any(), anyString());
        verify(hostService).recordProbe(HOST_ID, false, HostService.CREDENTIAL_BROKEN_HINT);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 8})
    void probeOne_whenHostIsAlreadyBeingRead_returns429InsteadOfFakeOffline(int repeats) {
        try (SshReadGate.Permit held = gate.acquire(HOST_ID)) {
            for (int i = 0; i < repeats; i++) {
                BizException e = assertThrows(BizException.class, () -> service.probeOne(HOST_ID, "operator"));
                assertEquals(429, e.getCode());
            }
            verify(ssh, never()).testConnect(any(), anyString());
            verify(hostService, never()).recordProbe(anyLong(), anyBoolean(), any());
            verify(audit, never()).recordForHost(any(Host.class), anyString(), anyString(), anyString(),
                anyBoolean(), any(), any(), any(), any(), anyLong());
        }
    }

    @Test
    void unconfirmedHostSkipsProbeAndNeverBecomesOffline() {
        stale.setHostKeyFp(null);
        when(repo.findAll()).thenReturn(List.of(stale));
        assertEquals(0, service.probeAll());
        assertThrows(BizException.class, () -> service.probeOne(HOST_ID, "operator"));
        verify(ssh, never()).testConnect(any(), anyString());
        verify(hostService, never()).recordProbe(anyLong(), anyBoolean(), any());
    }

    @Test
    void probeAll_whenHostIsBusy_skipsWithoutWritingOffline() {
        Host busy = host();
        busy.setStatus(Host.STATUS_UNKNOWN);
        when(repo.findAll()).thenReturn(List.of(busy));

        try (SshReadGate.Permit held = gate.acquire(HOST_ID)) {
            assertEquals(0, service.probeAll());
        }

        verify(ssh, never()).testConnect(any(), anyString());
        verify(hostService, never()).recordProbe(anyLong(), anyBoolean(), any());
        assertEquals(Host.STATUS_UNKNOWN, busy.getStatus(),
            "后台拿不到许可应直接跳过，不能把主机写成离线");
    }

    @Test
    void probeOne_writesOnlyMinimalAuditMetadata() {
        when(ssh.testConnect(any(Host.class), eq("pw"))).thenReturn(connected());

        service.probeOne(HOST_ID, "operator");

        // 只记实际操作者/主机/固定类别/结果/耗时；不写口令、命令输出或错误正文。
        verify(audit).recordForHost(org.mockito.ArgumentMatchers.argThat(h -> HOST_ID.equals(h.getId())), eq("operator"), eq("主机可达性探测"),
            eq(CommandAudit.SOURCE_HOSTINFO), eq(true), isNull(), isNull(), isNull(), isNull(),
            anyLong());
    }

    @Test
    void probeOne_auditFailureDoesNotBreakProbeResult() {
        when(ssh.testConnect(any(Host.class), eq("pw"))).thenReturn(connected());
        doThrow(new IllegalStateException("audit down"))
            .when(audit).recordForHost(any(Host.class), anyString(), anyString(), anyString(), anyBoolean(),
                any(), any(), any(), any(), anyLong());

        Map<String, Object> result = service.probeOne(HOST_ID, "operator");

        assertEquals(true, result.get("online"));
    }

    private static Host host() {
        Host h = new Host();
        h.setHostKeyFp("SHA256:" + "A".repeat(43));
        h.setId(HOST_ID);
        h.setName("probe-target");
        h.setHost("127.0.0.1");
        h.setPort(22);
        h.setUsername("tester");
        h.setPasswordEnc("enc");
        h.setCreatedBy("alice");
        return h;
    }

    private static SshExecutor.SshConnectResult connected() {
        return new SshExecutor.SshConnectResult(true, "ssh-ed25519", "SHA256:test",
            "SSH-2.0-Test", null, 12, null);
    }
}
