package com.aiops.managed.sshd;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SshManagementServiceTest {
    private final ManagedExecutor executor = mock(ManagedExecutor.class);
    private final SshManagementService service = new SshManagementService(executor);

    @Test
    void everyWriteAndPrivateKeyExportRequireAssetWritePermissionFirst() {
        doThrow(new BizException(403, "只有查看权限")).when(executor).assertWritable(1L, "viewer");
        for (String action : new String[]{"service", "setting", "save-config", "create-key", "delete-key",
            "private-key", "save-authorized-keys", "disconnect"}) {
            assertThrows(BizException.class, () -> service.write(1L, "viewer", action, Map.of()));
        }
        verify(executor, never()).writeSensitive(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt());
        verify(executor, never()).read(any(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void rejectsCommandInjectionInvalidPortsAndPaths() {
        for (var input : java.util.List.of(
            Map.<String, Object>of("key", "port", "value", "22; reboot"),
            Map.<String, Object>of("key", "port", "value", "65536"),
            Map.<String, Object>of("key", "listenaddress", "value", "example.com"),
            Map.<String, Object>of("key", "listenaddress", "value", "127.0.0.1\nInclude /tmp/x"),
            Map.<String, Object>of("key", "arbitrary-command", "value", "yes"))) {
            assertThrows(BizException.class, () -> SshManagementService.validate("setting", input));
        }
        assertThrows(BizException.class, () -> SshManagementService.validate("service", Map.of("operation", "stop; reboot")));
        assertThrows(BizException.class, () -> SshManagementService.validate("delete-key", Map.of("name", "../id_rsa")));
    }

    @Test
    void acceptsIPv4IPv6AndDefaultPort22() {
        assertDoesNotThrow(() -> SshManagementService.validate("setting", Map.of("key", "port", "value", "22")));
        assertDoesNotThrow(() -> SshManagementService.validate("setting", Map.of("key", "listenaddress", "value", "0.0.0.0,::")));
    }

    @Test
    void configUpdatesRequireOriginalRevisionAndSessionIdentityCannotBeOmitted() {
        assertThrows(BizException.class, () -> SshManagementService.validate("save-config", Map.of("content", "Port 22")));
        assertThrows(BizException.class, () -> SshManagementService.validate("disconnect", Map.of("pid", 1, "identity", "9")));
        assertThrows(BizException.class, () -> SshManagementService.validate("disconnect", Map.of("pid", 20.5, "identity", "9")));
        assertThrows(BizException.class, () -> SshManagementService.validate("disconnect", Map.of("pid", 20)));
        assertThrows(BizException.class, () -> SshManagementService.validate("save-config",
            Map.of("content", "你".repeat(21846), "revision", "a".repeat(64))));
    }

    @Test
    void secretsAreEncodedAndOnlyUseSensitiveAuditedChannel() {
        when(executor.writeSensitiveInput(eq(1L), eq("owner"), anyString(), eq(ManagedSource.SSHD), anyString(), eq(60), any(byte[].class)))
            .thenReturn("{\"items\":[],\"user\":\"root\"}");
        service.write(1L, "owner", "create-key", Map.of("name", "deploy", "algorithm", "ed25519", "passphrase", "secret-password"));
        var command = org.mockito.ArgumentCaptor.forClass(String.class);
        var input = org.mockito.ArgumentCaptor.forClass(byte[].class);
        verify(executor).writeSensitiveInput(eq(1L), eq("owner"), eq("SSH 管理：create-key"), eq(ManagedSource.SSHD), command.capture(), eq(60),input.capture());
        assertTrue(input.getValue().length > 0);
        org.junit.jupiter.api.Assertions.assertArrayEquals(new byte[input.getValue().length],input.getValue());
        assertTrue(command.getValue().startsWith("python3 -c '"));
        assertFalse(command.getValue().contains("secret-password"));
    }

    @Test
    void malformedReadsAndRemoteErrorsNeverReturnFakeEmptyState() {
        Host host = new Host();
        when(executor.require(1L, "owner")).thenReturn(host);
        when(executor.read(eq(host), eq("owner"), anyString(), eq(ManagedSource.SSHD), anyString()))
            .thenReturn("{\"error\":\"未安装 OpenSSH 服务\"}", "not json");
        assertEquals("未安装 OpenSSH 服务", assertThrows(BizException.class, () -> service.read(1L, "owner", "state")).getMessage());
        assertThrows(BizException.class, () -> service.read(1L, "owner", "state"));
        assertThrows(BizException.class, () -> service.read(1L, "owner", "private-key"));
    }
}
