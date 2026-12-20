package com.aiops.managed;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.UserRepositories;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class ManagedWriteScriptTest {
    @Test
    void disabledWritesAndChangedIdentityCannotSendScript() {
        var hosts = mock(HostService.class); var ssh = mock(SshExecutor.class);
        var exec = new ManagedExecutor(hosts, ssh, mock(SshReadGate.class), mock(AuditQueryService.class), mock(UserRepositories.UserRepo.class));
        assertEquals(403, assertThrows(BizException.class, () -> exec.runWriteScript(1, "alice", "fingerprint", null, "导入证书", "WEBSITE", new byte[0], 120)).getCode());
        ReflectionTestUtils.setField(exec, "enabled", true);
        var host = new Host(); host.setId(1L); host.setHostKeyFp("changed");
        when(hosts.require(1L)).thenReturn(host);
        assertEquals(409, assertThrows(BizException.class, () -> exec.runWriteScript(1, "alice", "fingerprint", null, "导入证书", "WEBSITE", new byte[0], 120)).getCode());
        verifyNoInteractions(ssh);
    }
    @Test
    void privateInputTravelsThroughStdinAndAuditDoesNotContainIt() {
        var hosts = mock(HostService.class); var ssh = mock(SshExecutor.class);
        var gate = mock(SshReadGate.class); var audit = mock(AuditQueryService.class);
        var exec = new ManagedExecutor(hosts, ssh, gate, audit, mock(UserRepositories.UserRepo.class));
        ReflectionTestUtils.setField(exec, "enabled", true);
        var host = new Host(); host.setId(1L); host.setHostKeyFp("fingerprint");
        when(hosts.require(1L)).thenReturn(host); when(hosts.decryptPassword(host)).thenReturn("fixture-password");
        when(gate.acquire(1L)).thenReturn(mock(SshReadGate.Permit.class));
        byte[] input = "fixture-private-material".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        when(ssh.execWithInput(eq(host), anyString(), eq("bash -s"), eq(120), same(input)))
            .thenReturn(new SshExecutor.SshExecResult(0, "@@OK", "", 10, false, null));
        assertEquals("@@OK", exec.runWriteScript(1, "alice", "fingerprint", null, "导入证书", "WEBSITE", input, 120));
        verify(ssh).execWithInput(eq(host), anyString(), eq("bash -s"), eq(120), same(input));
        assertTrue(mockingDetails(audit).getInvocations().stream().anyMatch(i -> i.getMethod().getName().equals("recordForHost")));
        for (var invocation : mockingDetails(audit).getInvocations())
            for (Object arg : invocation.getArguments()) assertFalse(String.valueOf(arg).contains("fixture-private-material"));
    }
}
