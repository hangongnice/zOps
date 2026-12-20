package com.aiops.hostinfo;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class HostStatusDetailsTest {
    @Test
    void parsesReadOnlySnapshotAndFailsClosedForMissingFields() {
        HostService hosts = mock(HostService.class);
        SshExecutor ssh = mock(SshExecutor.class);
        Host host = new Host(); host.setId(1L);
        when(hosts.require(1L)).thenReturn(host);
        when(hosts.decryptPassword(host)).thenReturn("synthetic");
        var service = new HostInfoService(hosts, ssh, new SshReadGate(4), mock(AuditQueryService.class));
        String json = "{\"cpu\": {\"model\": \"CPU\", \"physicalCores\": null, \"logicalCores\": 2, \"frequencyMHz\": null, \"usage\": [1.0, 2.0], \"load1\": 1.0, \"load5\": 2.0, \"load15\": 3.0}, \"memory\": {\"total\": 1024, \"used\": 512, \"free\": 512, \"available\": 512, \"shared\": 0, \"cached\": 0, \"swapTotal\": 0, \"swapUsed\": 0}, \"disk\": {\"device\": \"/dev/vda1\", \"mount\": \"/\", \"type\": \"ext4\", \"total\": 1024, \"used\": 512, \"free\": 512, \"available\": 512, \"inodesTotal\": 100, \"inodesUsed\": 20, \"inodesFree\": 80}}";
        when(ssh.exec(eq(host), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(0, json, "", 1, false, null));
        assertEquals(2, service.statusDetails(1L, "operator").cpu().logicalCores());
        verify(hosts).assertCanUse(host, "operator");
        when(ssh.exec(eq(host), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(0, "{}", "", 1, false, null));
        assertThrows(BizException.class, () -> service.statusDetails(1L, "operator"));
    }

    @Test
    void processMutationDoesNotUseReadOnlySshChannel() {
        var ssh = mock(SshExecutor.class);
        var service = new HostInfoService(mock(HostService.class), ssh, new SshReadGate(4), mock(AuditQueryService.class));
        assertThrows(BizException.class, () -> service.killProcess(1L, "operator", 123, false));
        assertThrows(BizException.class, () -> service.killProcess(1L, "operator", 1, false));
        verifyNoInteractions(ssh);
    }
}
