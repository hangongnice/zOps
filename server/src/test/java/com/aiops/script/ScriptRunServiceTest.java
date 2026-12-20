package com.aiops.script;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshExecutor.SshExecResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 脚本执行：走同一条只读护栏与审计，不是绕过护栏的后门。 */
@ExtendWith(MockitoExtension.class)
class ScriptRunServiceTest {

    @Mock ScriptLibraryService library;
    @Mock HostService hostService;
    @Mock SshExecutor ssh;
    @Mock CommandGuard guard;
    @Mock AuditQueryService audit;

    private ScriptRunService service;
    private Host host;
    private ScriptLibrary script;

    @BeforeEach
    void setUp() {
        service = new ScriptRunService(library, hostService, ssh, guard, audit);
        host = new Host();
        host.setId(7L);
        script = new ScriptLibrary();
        script.setName("检查磁盘");
        script.setScript("df -h");
        lenient().when(library.require(5L, "alice")).thenReturn(script);
        lenient().when(hostService.require(7L)).thenReturn(host);
        lenient().when(hostService.decryptPassword(host)).thenReturn("pw");
    }

    @Test
    @DisplayName("写命令被护栏拦下：不连主机，但仍写一条拒绝审计")
    void writeCommandIsBlocked() {
        script.setScript("rm -rf /tmp/x");
        when(guard.check(eq("rm -rf /tmp/x"), eq(CommandAudit.SOURCE_SCRIPT)))
            .thenReturn(CommandGuard.GuardDecision.hardBlock("删除文件"));

        BizException e = assertThrows(BizException.class,
            () -> service.run(7L, 5L, "alice"));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("只读"));
        verify(ssh, never()).exec(any(), anyString(), anyString(), anyInt());
        verify(audit).recordForHost(org.mockito.ArgumentMatchers.argThat(h -> Long.valueOf(7L).equals(h.getId())), eq("alice"), eq("rm -rf /tmp/x"),
            eq(CommandAudit.SOURCE_SCRIPT), eq(false), eq("删除文件"), isNull(), isNull(), isNull(),
            eq(0L));
    }

    @Test
    @DisplayName("只读脚本正常执行并记录输出")
    void readOnlyScriptRuns() {
        when(guard.check(anyString(), anyString())).thenReturn(CommandGuard.GuardDecision.allow());
        when(ssh.exec(any(), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecResult(0, "Filesystem  Size\n/dev/sda1 40G", "", 12, false, null));

        Map<String, Object> out = service.run(7L, 5L, "alice");
        assertEquals(true, out.get("success"));
        assertEquals(0, out.get("exitCode"));
        assertTrue(String.valueOf(out.get("stdout")).contains("/dev/sda1"));
        verify(audit).recordForHost(org.mockito.ArgumentMatchers.argThat(h -> Long.valueOf(7L).equals(h.getId())), eq("alice"), eq("df -h"), eq(CommandAudit.SOURCE_SCRIPT),
            eq(true), isNull(), eq(0), anyString(), anyString(), anyLong());
    }

    @Test
    @DisplayName("主机不属于操作者时直接拒绝")
    void hostPermissionChecked() {
        org.mockito.Mockito.doThrow(new BizException(403, "无权使用这台主机"))
            .when(hostService).assertCanUse(host, "alice");
        BizException e = assertThrows(BizException.class, () -> service.run(7L, 5L, "alice"));
        assertEquals(403, e.getCode());
        verify(ssh, never()).exec(any(), anyString(), anyString(), anyInt());
    }

    @Test
    @DisplayName("连接失败也能把原因带出去")
    void connectionFailureSurfaced() {
        when(guard.check(anyString(), anyString())).thenReturn(CommandGuard.GuardDecision.allow());
        when(ssh.exec(any(), anyString(), anyString(), anyInt()))
            .thenReturn(SshExecResult.failed("连接超时：主机不可达", 30_000, false));

        Map<String, Object> out = service.run(7L, 5L, "alice");
        assertFalse((Boolean) out.get("success"));
        assertTrue(String.valueOf(out.get("error")).contains("连接超时"));
    }
}
