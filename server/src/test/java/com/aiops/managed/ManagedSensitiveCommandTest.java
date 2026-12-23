package com.aiops.managed;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 系统口令命令仍受写权限约束，审计不生成口令相关指纹。 */
class ManagedSensitiveCommandTest {
    @Test
    void installBindsHostAndTeamAndPassesPayloadOnlyThroughStdin() {
        HostService hosts = mock(HostService.class);
        SshExecutor ssh = mock(SshExecutor.class);
        AuditQueryService audit = mock(AuditQueryService.class);
        ManagedExecutor managed = new ManagedExecutor(hosts, ssh, new SshReadGate(1), audit, null);
        ReflectionTestUtils.setField(managed, "enabled", true);
        Host host = new Host();
        host.setId(9L);
        host.setTeamId(42L);
        host.setHostKeyFp("pinned");
        byte[] script = "test fixture with private token".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        when(hosts.require(9L)).thenReturn(host);
        assertThrows(BizException.class, () -> managed.runAdminScript(9L, "owner", "old-key", 42L, "安装", ManagedSource.K3S_INSTALL, script, 25));
        assertThrows(BizException.class, () -> managed.runAdminScript(9L, "owner", "pinned", 33L, "安装", ManagedSource.K3S_INSTALL, script, 25));
        verifyNoInteractions(ssh, audit);
        when(hosts.decryptPassword(host)).thenReturn("test-only");
        when(ssh.execWithInput(host, "test-only", "bash -s", 25, script))
            .thenReturn(new SshExecutor.SshExecResult(0, "STARTED", "", 1, false, null));
        assertEquals("STARTED", managed.runAdminScript(9L, "owner", "pinned", 42L, "安装", ManagedSource.K3S_INSTALL, script, 25));
        verify(audit).recordForHost(eq(host), eq("owner"), eq(ManagedExecutor.auditSummary("安装", "<敏感命令>")),
            eq(ManagedSource.K3S_INSTALL), eq(true), isNull(), eq(0), isNull(), isNull(), eq(1L));
    }

    @Test void unconfirmedAuditDoesNotChangeOrReplayRemoteResult() {
        var hosts = mock(HostService.class);
        var ssh = mock(SshExecutor.class);
        var audit = mock(AuditQueryService.class);
        var notices = mock(com.aiops.notice.NoticeService.class);
        var managed = new ManagedExecutor(hosts, ssh, new SshReadGate(1), audit, null);
        ReflectionTestUtils.setField(managed, "enabled", true);
        ReflectionTestUtils.setField(managed, "notices", notices);
        var host = new Host();
        host.setId(9L);
        host.setHostKeyFp("fixture");
        when(hosts.require(9L)).thenReturn(host);
        when(hosts.decryptPassword(host)).thenReturn("fixture");
        byte[] script = new byte[]{1};
        when(ssh.execWithInput(host, "fixture", "bash -s", 25, script))
            .thenReturn(new SshExecutor.SshExecResult(0, "STARTED", "", 1, false, null));
        when(audit.recordForHost(any(), anyString(), anyString(), anyString(), anyBoolean(),
            any(), any(), any(), any(), anyLong())).thenThrow(new IllegalStateException("storage unavailable"));
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        var attributes = new org.springframework.web.context.request.ServletRequestAttributes(
            new org.springframework.mock.web.MockHttpServletRequest(), response);
        var flag = new java.util.concurrent.atomic.AtomicBoolean();
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(attributes);
        try {
            ScopedValue.where(ManagedExecutor.AUDIT_FAILED, flag).run(() ->
                assertEquals("STARTED", managed.runAdminScript(9L, "owner", "fixture", null,
                    "安装", ManagedSource.K3S_INSTALL, script, 25)));
            assertTrue(flag.get());
            assertEquals("unconfirmed", response.getHeader("X-ZOps-Audit"));
            verifyNoInteractions(notices);
            verify(ssh).execWithInput(host, "fixture", "bash -s", 25, script);
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
        doThrow(new IllegalStateException("storage unavailable")).when(notices).notifyAuditFailure("owner",9L,true);
        assertEquals("STARTED", managed.runAdminScript(9L, "owner", "fixture", null,
            "安装", ManagedSource.K3S_INSTALL, script, 25));
        verify(notices).notifyAuditFailure("owner",9L,true);
        verify(ssh,times(2)).execWithInput(host,"fixture","bash -s",25,script);
    }

    @Test
    void sensitiveWriteUsesFixedAuditTemplateAndKeepsWriteGate() {
        HostService hosts = mock(HostService.class);
        SshExecutor ssh = mock(SshExecutor.class);
        AuditQueryService audit = mock(AuditQueryService.class);
        ManagedExecutor managed = new ManagedExecutor(hosts, ssh, new SshReadGate(1), audit, null);
        assertThrows(BizException.class, () -> managed.writeSensitive(1L, "owner", "修改系统密码", "TOOLBOX", "secret-command", 25));
        verifyNoInteractions(ssh, audit);

        ReflectionTestUtils.setField(managed, "enabled", true);
        Host host = new Host();
        host.setId(1L);
        when(hosts.require(1L)).thenReturn(host);
        when(hosts.decryptPassword(host)).thenReturn("old-password");
        when(ssh.exec(eq(host), anyString(), eq("secret-command"), eq(25)))
            .thenReturn(new SshExecutor.SshExecResult(0, "", "", 1, false, null));
        managed.writeSensitive(1L, "owner", "修改系统密码", "TOOLBOX", "secret-command", 25);
        verify(hosts).assertCanUse(host, "owner");
        verify(audit).recordForHost(eq(host), eq("owner"), eq(ManagedExecutor.auditSummary("修改系统密码", "<敏感命令>")),
            eq("TOOLBOX"), eq(true), isNull(), eq(0), isNull(), isNull(), eq(1L));
    }
}
