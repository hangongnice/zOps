package com.aiops.vm;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.managed.ManagedExecutor;
import com.aiops.ssh.SshExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 真实H2事务边界与状态回填；所有远端操作均为mock。 */
@SpringBootTest
@ActiveProfiles("test")
class VmIsoTransactionTest {
    private static final long HOST = 999999101L;
    @Autowired VmIsoService service;
    @Autowired VmIsoRepo repo;
    @MockitoBean HostService hosts;
    @MockitoBean ManagedExecutor managed;
    @MockitoBean SshExecutor ssh;
    Host host;
    String path;
    @BeforeEach void setUp() {
        host = new Host(); host.setId(HOST);
        when(hosts.require(HOST)).thenReturn(host);
        when(hosts.decryptPassword(host)).thenReturn("synthetic");
        path = "/data/iso-" + UUID.randomUUID() + ".iso";
    }
    @AfterEach void cleanup() { repo.deleteAll(repo.findByHostIdOrderByCreatedAtDesc(HOST)); }

    @Test void failedDownloadPersistsFailureOutsideSshTransaction() {
        when(managed.write(eq(HOST), eq("operator"), anyString(), anyString(), anyString(), anyInt()))
            .thenAnswer(call -> {
                assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                assertTrue(repo.findByHostIdAndPath(HOST, path).isPresent(), "SSH前记录已经独立提交");
                throw new BizException(502, "模拟下载失败");
            });
        assertThrows(BizException.class, () -> service.downloadFromUrl(HOST, "test", "debian", "https://example.com/test.iso", path, "", "operator"));
        VmIso saved = repo.findByHostIdAndPath(HOST, path).orElseThrow();
        assertEquals(VmIso.STATUS_FAILED, saved.getStatus());
        assertTrue(saved.getError().contains("模拟下载失败"));
    }

    @Test void unknownDownloadCanBeConfirmedWithoutReplaying() {
        when(managed.write(eq(HOST), eq("operator"), anyString(), anyString(), anyString(), anyInt())).thenReturn("@@DOWNLOADED");
        var result = service.downloadFromUrl(HOST, "test", "debian", "https://example.com/test.iso", path, "", "operator");
        assertEquals(VmIso.STATUS_UNVERIFIED, result.status());
        assertEquals("UNKNOWN", result.probeStatus());
        when(ssh.exec(eq(host), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(0, "@@0|EXISTS|4096", "", 1, false, null));
        var confirmed = service.list(HOST, "operator").getFirst();
        assertEquals(VmIso.STATUS_READY, confirmed.status());
        assertEquals(4096, confirmed.sizeBytes());
        verify(managed).write(eq(HOST), eq("operator"), anyString(), anyString(), anyString(), anyInt());
    }

    @Test void offlineRegisterDoesNotCreateReadyRecord() {
        assertThrows(BizException.class, () -> service.registerExisting(HOST, "test", "debian", path, "", "operator"));
        assertTrue(repo.findByHostIdAndPath(HOST, path).isEmpty());
    }
}
