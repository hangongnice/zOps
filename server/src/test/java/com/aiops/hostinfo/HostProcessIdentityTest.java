package com.aiops.hostinfo;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.host.HostService;
import com.aiops.host.Host;
import com.aiops.managed.ManagedExecutor;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class HostProcessIdentityTest {
    private static final String BOOT = "a1234567-1234-1234-1234-123456789012";
    private final ManagedExecutor managed = mock(ManagedExecutor.class);
    private final HostInfoService service = new HostInfoService(mock(HostService.class), mock(SshExecutor.class),
        new SshReadGate(4), mock(AuditQueryService.class));

    HostProcessIdentityTest() { ReflectionTestUtils.setField(service, "managed", managed); }

    @Test void oldClientAndMalformedIdentityCannotWrite() {
        assertEquals(409, assertThrows(BizException.class, () -> service.killProcess(1L, "alice", 123, false)).getCode());
        assertEquals(409, assertThrows(BizException.class, () -> service.killProcess(1L, "alice", 123, false, BOOT, "1;id")).getCode());
        verifyNoInteractions(managed);
    }

    @Test void confirmedIdentityUsesManagedWriteAndConflictsAreReported() {
        service.killProcess(1L, "alice", 123, false, BOOT, "42");
        verify(managed).write(eq(1L), eq("alice"), anyString(), anyString(),
            argThat(command -> command.contains(" 123 " + BOOT + " 42 0")), anyInt());
        when(managed.write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt()))
            .thenThrow(new BizException(500, "OPSMIND_PROCESS_CONFLICT"));
        assertEquals(409, assertThrows(BizException.class,
            () -> service.killProcess(1L, "alice", 123, false, BOOT, "42")).getCode());
    }

    @Test void processListReturnsOnlySampledIdentity() {
        var hosts = mock(HostService.class);
        var ssh = mock(SshExecutor.class);
        var host = new Host(); host.setId(1L); host.setName("test");
        when(hosts.require(1L)).thenReturn(host);
        when(hosts.decryptPassword(host)).thenReturn("synthetic");
        when(ssh.exec(eq(host), anyString(), anyString(), anyInt())).thenReturn(new SshExecutor.SshExecResult(0,
            "@@PS\n123 1 root 1.0 2.0 100 S 10 worker worker\n124 1 root 1.0 2.0 100 S 10 worker worker\n"
                + "@@LOAD\n0 0 0\n@@UP\n100 0\n@@IDENT\n123 " + BOOT + " 42\n", "", 1, false, null));
        var reader = new HostInfoService(hosts, ssh, new SshReadGate(4), mock(AuditQueryService.class));
        var items = reader.processes(1L, "alice").items();
        assertEquals(BOOT, items.get(0).bootId());
        assertEquals("42", items.get(0).startTicks());
        assertNull(items.get(1).bootId());
    }

    @Test void revokedAuthorizationIsPropagated() {
        when(managed.write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt()))
            .thenThrow(new BizException(403, "没有权限"));
        assertEquals(403, assertThrows(BizException.class,
            () -> service.killProcess(1L, "alice", 123, true, BOOT, "42")).getCode());
    }
}
