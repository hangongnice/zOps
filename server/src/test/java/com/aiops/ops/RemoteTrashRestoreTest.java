package com.aiops.ops;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RemoteTrashRestoreTest {
    @Test
    void protectedOriginNeverDispatchesRestore() {
        var hosts = mock(HostService.class);
        var ssh = mock(SshExecutor.class);
        var host = new Host(); host.setId(1L);
        when(hosts.require(1L)).thenReturn(host);
        when(hosts.decryptPassword(host)).thenReturn("synthetic");
        when(ssh.exec(eq(host), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(0, "/etc/forbidden", "", 1, false, null));
        var trash = new RemoteTrashService(hosts, ssh, mock(SshReadGate.class), mock(AuditQueryService.class));
        assertThrows(BizException.class, () -> trash.restore(1L, "entry", "operator"));
        var command = ArgumentCaptor.forClass(String.class);
        verify(ssh).exec(eq(host), anyString(), command.capture(), anyInt());
        assertTrue(command.getValue().endsWith("'trash-origin' 'entry'"));
    }

    @Test
    void normalOriginUsesFixedValidatedTargetAndDedicatedAction() {
        var hosts = mock(HostService.class);
        var ssh = mock(SshExecutor.class);
        var host = new Host(); host.setId(1L);
        when(hosts.require(1L)).thenReturn(host);
        when(hosts.decryptPassword(host)).thenReturn("synthetic");
        when(ssh.exec(eq(host), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(0, "/data/file", "", 1, false, null))
            .thenReturn(new SshExecutor.SshExecResult(0, "", "", 1, false, null));
        var trash = new RemoteTrashService(hosts, ssh, mock(SshReadGate.class), mock(AuditQueryService.class));
        assertEquals("/data/file", trash.restore(1L, "entry", "operator"));
        var command = ArgumentCaptor.forClass(String.class);
        verify(ssh, times(2)).exec(eq(host), anyString(), command.capture(), anyInt());
        assertTrue(command.getAllValues().get(1).endsWith("'trash-restore' 'entry' '/data/file'"));
    }
}
