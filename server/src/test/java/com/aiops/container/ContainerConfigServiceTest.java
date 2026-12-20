package com.aiops.container;

import com.aiops.common.BizException;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class ContainerConfigServiceTest {
    @Test
    void rejectsInvalidConfigBeforeRemoteWrite() {
        var executor = mock(ManagedExecutor.class);
        var service = new ContainerConfigService(executor);
        assertThrows(BizException.class, () -> service.save(3L, "alice",
            new ContainerConfigService.ConfigForm("[]", "a".repeat(64))));
        assertThrows(BizException.class, () -> service.save(3L, "alice",
            new ContainerConfigService.ConfigForm("{ broken", "a".repeat(64))));
        verifyNoInteractions(executor);
    }

    @Test
    void saveUsesDeploymentAuthorizationAndSensitiveAuditChannel() {
        var executor = mock(ManagedExecutor.class);
        when(executor.writeSensitive(eq(3L), eq("alice"), anyString(), eq(ManagedSource.CONTAINER_WRITE), anyString(), eq(180)))
            .thenReturn("{\"pendingRestart\":true}");
        var service = new ContainerConfigService(executor);
        assertEquals(true, service.save(3L, "alice",
            new ContainerConfigService.ConfigForm("{\"registry-mirrors\":[]}", "a".repeat(64))).get("pendingRestart"));
        verify(executor).assertManageable(3L, "alice");
        verify(executor).writeSensitive(eq(3L), eq("alice"), eq("Docker 配置：save"),
            eq(ManagedSource.CONTAINER_WRITE), startsWith("python3 -c "), eq(180));
    }

    @Test
    void rejectedDeploymentGrantStopsRemoteExecution() {
        var executor = mock(ManagedExecutor.class);
        doThrow(new BizException(403, "没有部署授权")).when(executor).assertManageable(3L, "alice");
        var service = new ContainerConfigService(executor);
        assertThrows(BizException.class, () -> service.restart(3L, "alice",
            new ContainerConfigService.ConfigForm(null, "a".repeat(64))));
        verify(executor, never()).writeSensitive(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt());
    }
}
