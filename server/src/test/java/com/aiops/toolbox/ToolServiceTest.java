package com.aiops.toolbox;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.managed.ManagedExecutor;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 服务操作只接受固定服务与动作，真实错误不能冒充未安装。 */
class ToolServiceTest {
    private final HostService hosts = mock(HostService.class);
    private final SshExecutor ssh = mock(SshExecutor.class);
    private final ManagedExecutor managed = mock(ManagedExecutor.class);
    private final ToolService service = new ToolService(hosts, ssh, new SshReadGate(1),
        mock(AuditQueryService.class), managed);

    @Test
    void rejectsUnlistedServicesAndActionsBeforeExecuting() {
        for (String unit : new String[]{"sshd", "vsftpd;id", "../supervisor"}) {
            assertThrows(BizException.class, () -> service.operate(1L, unit, "start", "owner"));
        }
        for (String action : new String[]{"enable", "uninstall", "start;id"}) {
            assertThrows(BizException.class, () -> service.operate(1L, "supervisor", action, "owner"));
        }
        verifyNoInteractions(managed, ssh);
    }

    @Test
    void allKnownServicesUseManagedWriteWithBoundedCommands() {
        for (String unit : new String[]{"supervisor", "clamav-daemon", "pure-ftpd", "vsftpd", "fail2ban"}) {
            for (String action : new String[]{"start", "stop", "restart"}) {
                service.operate(1L, unit, action, "owner");
                verify(managed).write(eq(1L), eq("owner"), anyString(), eq(CommandAudit.SOURCE_TOOLBOX),
                    contains("systemctl " + action + " -- " + unit + " 2>&1"), eq(25));
            }
        }
    }

    @Test
    void installUsesOnlyFixedPackagesAndLongerTimeout() {
        service.operate(1L, "clamav-daemon", "install", "owner");
        verify(managed).write(eq(1L), eq("owner"), anyString(), eq(CommandAudit.SOURCE_TOOLBOX),
            contains("apt-get install -y -- clamav clamav-daemon 2>&1"), eq(300));
    }

    @Test
    void detectionDistinguishesInstalledStoppedAndRunning() {
        mockDetection(0, "supervisor|/usr/bin/supervisord|inactive\nvsftpd|/usr/sbin/vsftpd|active\nfail2ban|none|inactive\n");
        var items = service.check(1L, "owner");
        assertTrue(items.get(0).installed());
        assertFalse(items.get(0).running());
        assertTrue(items.get(1).running());
        assertFalse(items.get(2).installed());
    }

    @Test
    void failedOrEmptyDetectionDoesNotPretendServicesAreUninstalled() {
        mockDetection(1, "检测失败");
        assertThrows(BizException.class, () -> service.check(1L, "owner"));
        mockDetection(0, "");
        assertThrows(BizException.class, () -> service.check(1L, "owner"));
    }

    private void mockDetection(int code, String output) {
        Host host = new Host();
        host.setId(1L);
        when(hosts.require(1L)).thenReturn(host);
        when(hosts.decryptPassword(host)).thenReturn("mock-password");
        when(ssh.exec(eq(host), anyString(), eq(ToolService.CHECK_COMMAND), eq(25)))
            .thenReturn(new SshExecutor.SshExecResult(code, output, "", 1, false, null));
    }
}
