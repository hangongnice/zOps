package com.aiops.hostinfo;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 新增只读 SSH 入口的最小审计与展示脱敏（R16）。
 *
 * <p>审计只允许操作者/主机/类别/状态/耗时；进程 args 里的口令不能原样返回，
 * 审计写失败也不能让只读查询整体失败。
 */
class HostInfoServiceAuditTest {

    private final HostService hostService = mock(HostService.class);
    private final SshExecutor ssh = mock(SshExecutor.class);
    private final AuditQueryService audit = mock(AuditQueryService.class);
    private final HostInfoService service =
        new HostInfoService(hostService, ssh, new SshReadGate(4), audit);

    private final Host host = host();

    @Test
    void databaseDiscoveryChecksHostAccessBeforeOpeningSsh() {
        when(hostService.require(7L)).thenReturn(host);
        org.mockito.Mockito.doThrow(new com.aiops.common.BizException(403, "没有主机权限"))
            .when(hostService).assertCanUse(host, "viewer");
        assertEquals(403, assertThrows(com.aiops.common.BizException.class,
            () -> service.databaseServices(7L, "viewer")).getCode());
        org.mockito.Mockito.verifyNoInteractions(ssh);
    }

    @Test
    void diskReadReturnsOnlyAuthorizedHostDataAndDistinguishesPartialFailures() {
        when(hostService.require(7L)).thenReturn(host);
        when(hostService.decryptPassword(host)).thenReturn("ssh-pass");
        when(ssh.exec(eq(host), anyString(), eq(HostInfoService.DISK_COMMAND), org.mockito.ArgumentMatchers.anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(1, "@@DF\n@@NO_DF\n@@LSBLK\n{\"blockdevices\":[{\"name\":\"sda\",\"type\":\"disk\"}]}", "", 3, false, null))
            .thenReturn(new SshExecutor.SshExecResult(1, "@@DF\n/dev/sda1 90G 30G 60G 33% /\n@@LSBLK\n@@NO_LSBLK", "", 3, false, null))
            .thenReturn(new SshExecutor.SshExecResult(1, "@@DF\n@@NO_DF\n@@LSBLK\n@@NO_LSBLK", "", 3, false, null));
        var onlyDevice = service.disks(7L, "alice");
        assertEquals(7L, onlyDevice.hostId());
        assertEquals("sda", onlyDevice.devices().getFirst().name());
        assertEquals(1, onlyDevice.warnings().size());
        org.mockito.Mockito.verify(hostService).assertCanUse(host, "alice");
        var onlyDf = service.disks(7L, "alice");
        assertEquals("/", onlyDf.partitions().getFirst().mountedOn());
        assertEquals(1, onlyDf.warnings().size());
        assertThrows(com.aiops.common.BizException.class, () -> service.disks(7L, "alice"));
    }

    @Test
    void processReadIsAuditedWithoutRawOutputAndArgsAreRedacted() {
        when(hostService.require(7L)).thenReturn(host);
        when(hostService.decryptPassword(host)).thenReturn("ssh-pass");
        when(ssh.exec(any(), anyString(), anyString(), org.mockito.ArgumentMatchers.anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(0, processOutput(), "", 12, false, null));

        HostInfoModels.ProcessList result = service.processes(7L, "alice");

        assertNotNull(result);
        assertEquals(1, result.items().size());
        assertFalse(result.items().get(0).command().contains("supersecret"),
            "进程参数中的口令必须在展示前脱敏");

        verify(audit).recordForHost(org.mockito.ArgumentMatchers.argThat(h -> Long.valueOf(7L).equals(h.getId())), eq("alice"), eq("主机进程列表"),
            eq(CommandAudit.SOURCE_HOSTINFO), eq(true), isNull(), eq(0),
            isNull(), isNull(), anyLong());
    }

    @Test
    void auditFailureDoesNotBreakReadOnlyResult() {
        when(hostService.require(7L)).thenReturn(host);
        when(hostService.decryptPassword(host)).thenReturn("ssh-pass");
        when(ssh.exec(any(), anyString(), anyString(), org.mockito.ArgumentMatchers.anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(0, processOutput(), "", 12, false, null));
        when(audit.record(anyLong(), anyString(), anyString(), anyString(), eq(true),
            any(), any(), any(), any(), anyLong()))
            .thenThrow(new IllegalStateException("audit down"));

        HostInfoModels.ProcessList result = service.processes(7L, "alice");

        assertEquals(1, result.items().size(), "审计失败不应把只读结果变成错误");
    }

    private static Host host() {
        Host h = new Host();
        h.setId(7L);
        h.setName("host-7");
        h.setHost("10.0.0.7");
        h.setPort(22);
        h.setPasswordEnc("enc");
        return h;
    }

    private static String processOutput() {
        return String.join("\n",
            "@@PS",
            "123 1 root 1.5 2.0 1000 S 10 nginx --password=supersecret",
            "@@LOAD",
            "0.10 0.20 0.30 1/100 1234",
            "@@UP",
            "100.5 200.0");
    }
}
