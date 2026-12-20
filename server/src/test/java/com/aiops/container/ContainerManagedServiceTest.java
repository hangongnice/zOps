package com.aiops.container;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 写操作的执行通道：必须走 ManagedExecutor，且命令拼装后可核对。
 *
 * <p>这里只 mock 掉 SSH 与入库，不碰真实主机。重点验证三件事：
 * 1）命令确实从 ManagedExecutor.write 发出（统一审计、统一超时）；
 * 2）危险参数在执行前就被拒绝，根本不会调用 write；
 * 3）docker run 成功后才写 container_record。
 */
@ExtendWith(MockitoExtension.class)
class ContainerManagedServiceTest {

    @Mock HostService hostService;
    @Mock SshExecutor ssh;
    @Mock SshReadGate gate;
    @Mock AuditQueryService audit;
    @Mock ManagedExecutor managed;
    @Mock ContainerRecordRepo recordRepo;

    private ContainerService service;
    private final Host host = new Host();

    @BeforeEach
    void setUp() {
        service = new ContainerService(hostService, ssh, gate, audit, managed, recordRepo);
        host.setId(9L);
        host.setName("docker-host");
        org.mockito.Mockito.lenient().when(managed.require(any(), anyString())).thenReturn(host);
    }

    private static ContainerService.CreateForm minimal(String name, String image) {
        return new ContainerService.CreateForm(name, image, List.of(), List.of(), List.of(),
            null, null, null);
    }

    // ---------------- 走的是写通道 ----------------

    @Test
    void logsRedactBothStreamsAndRejectAnUnsuccessfulRead() {
        when(hostService.require(9L)).thenReturn(host);
        when(hostService.decryptPassword(host)).thenReturn("test-pass");
        when(ssh.exec(eq(host), eq("test-pass"), eq("docker logs --tail 300 a1b2c3d4 2>&1"), anyInt())).thenReturn(
            new SshExecutor.SshExecResult(0, "ready", "WARN password=test-secret", 2, false, null),
            new SshExecutor.SshExecResult(1, "No such container; password=test-secret", "", 2, false, null));
        assertEquals("ready\nWARN password=***", service.logs(9L, "a1b2c3d4", 300, "alice"));
        var denied = assertThrows(BizException.class, () -> service.logs(9L, "a1b2c3d4", 300, "alice"));
        assertTrue(denied.getMessage().contains("No such container"));
        assertTrue(!denied.getMessage().contains("test-secret"));
    }

    @Test
    void createUsesManagedExecutorAndRecords() {
        when(managed.write(eq(9L), eq("alice"), anyString(), eq(ManagedSource.CONTAINER_WRITE),
            anyString(), anyInt())).thenReturn("abc123def456\n");

        ContainerService.CreateForm form = new ContainerService.CreateForm(
            "web", "nginx:1.27", List.of("8080:80"), List.of("/srv/web:/data"),
            List.of("TZ=UTC"), "always", null, "演示");
        ContainerModels.CreatedContainer created =
            service.createContainer(9L, "alice", form);

        ArgumentCaptor<String> cmd = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> kind = ArgumentCaptor.forClass(String.class);
        verify(managed).write(eq(9L), eq("alice"), kind.capture(),
            eq(ManagedSource.CONTAINER_WRITE), cmd.capture(), eq(300));

        String command = cmd.getValue();
        assertTrue(command.startsWith("docker run -d "), command);
        assertTrue(command.contains("--name 'web'"), command);
        assertTrue(command.contains("--restart always"), command);
        assertTrue(command.contains("-p '8080:80'"), command);
        assertTrue(command.contains("-v '/srv/web:/data'"), command);
        assertTrue(command.contains("-e 'TZ=UTC'"), command);
        assertTrue(command.endsWith("'nginx:1.27' 2>&1"), command);
        assertTrue(kind.getValue().contains("web"), kind.getValue());

        assertEquals("abc123def456", created.containerId());
        assertEquals("web", created.name());
        assertTrue(created.recorded());
        verify(recordRepo).save(any(ContainerRecord.class));
    }

    @Test
    void createStillSucceedsWhenRecordFails() {
        when(managed.write(any(), anyString(), anyString(), anyString(), anyString(), anyInt()))
            .thenReturn("abc123\n");
        when(recordRepo.save(any(ContainerRecord.class)))
            .thenThrow(new RuntimeException("db down"));

        ContainerModels.CreatedContainer created =
            service.createContainer(9L, "alice", minimal("web", "nginx"));

        // 容器已经起来了：不能因为记录失败报错，让人以为没创建
        assertEquals("abc123", created.containerId());
        assertTrue(!created.recorded());
    }

    @Test
    void dangerousVolumeRejectedBeforeAnySsh() {
        assertThrows(BizException.class, () -> service.createContainer(9L, "alice",
            new ContainerService.CreateForm("evil", "alpine", List.of(),
                List.of("/var/run/docker.sock:/sock"), List.of(), null, null, null)));

        verify(managed, never()).write(any(), anyString(), anyString(), anyString(),
            anyString(), anyInt());
        verify(recordRepo, never()).save(any());
    }

    @Test
    void pullUsesManagedExecutorWithQuotedRef() {
        when(managed.write(eq(9L), eq("alice"), anyString(), eq(ManagedSource.CONTAINER_WRITE),
            anyString(), anyInt())).thenReturn("Status: Downloaded newer image for nginx:1.27\n");

        service.pullImage(9L, "alice", "nginx", "1.27");

        verify(managed).write(eq(9L), eq("alice"), anyString(),
            eq(ManagedSource.CONTAINER_WRITE), eq("docker pull 'nginx:1.27' 2>&1"), eq(300));
    }

    @Test
    void pullRejectsBadTagBeforeSsh() {
        assertThrows(BizException.class, () -> service.pullImage(9L, "alice", "nginx", "1.27;id"));
        verify(managed, never()).write(any(), anyString(), anyString(), anyString(), anyString(),
            anyInt());
    }

    @Test
    void removeImageBuildsRmiCommand() {
        when(managed.write(any(), anyString(), anyString(), anyString(), anyString(), anyInt()))
            .thenReturn("Untagged: nginx:1.27\n");

        service.removeImage(9L, "alice", "nginx:1.27", true);
        verify(managed).write(eq(9L), eq("alice"), anyString(),
            eq(ManagedSource.CONTAINER_WRITE), eq("docker rmi -f 'nginx:1.27' 2>&1"), eq(120));

        service.removeImage(9L, "alice", "sha256:abc123", false);
        verify(managed).write(eq(9L), eq("alice"), anyString(),
            eq(ManagedSource.CONTAINER_WRITE), eq("docker rmi 'sha256:abc123' 2>&1"), eq(120));
    }

    @Test
    void removeImageRejectsInjection() {
        for (String bad : new String[]{"nginx;id", "$(id)", "nginx`id`", "", null}) {
            assertThrows(BizException.class, () -> service.removeImage(9L, "alice", bad, false),
                "应拒绝镜像引用：" + bad);
        }
    }

    @Test
    void pruneRunsFixedCommand() {
        when(managed.write(any(), anyString(), anyString(), anyString(), anyString(), anyInt()))
            .thenReturn("Total reclaimed space: 0B\n");
        service.pruneImages(9L, "alice");
        verify(managed).write(eq(9L), eq("alice"), anyString(),
            eq(ManagedSource.CONTAINER_WRITE), eq("docker image prune -f 2>&1"), eq(120));
    }

    @Test
    void renameValidatesIdAndName() {
        when(managed.write(any(), anyString(), anyString(), anyString(), anyString(), anyInt()))
            .thenReturn("");
        service.renameContainer(9L, "alice", "a1b2c3d4", "new-name");
        verify(managed).write(eq(9L), eq("alice"), anyString(),
            eq(ManagedSource.CONTAINER_WRITE),
            eq("docker rename a1b2c3d4 'new-name' 2>&1"), eq(120));

        assertThrows(BizException.class,
            () -> service.renameContainer(9L, "alice", "a1b2c3d4", "bad name"));
        assertThrows(BizException.class,
            () -> service.renameContainer(9L, "alice", "a1b2;rm -rf /", "ok"));
    }
}
