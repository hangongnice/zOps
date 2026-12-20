package com.aiops.ops;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 文件元数据与回收站回归：验证目录统计、shell 路径转义和回收站标识。
 */
class RemoteFileMetaTest {
    @Test
    void decodesGroupEntriesWithEmptyAndNonemptyMemberLists() {
        HostService hosts = mock(HostService.class);
        SshExecutor ssh = mock(SshExecutor.class);
        Host host = new Host();
        host.setId(1L);
        when(hosts.require(1L)).thenReturn(host);
        when(hosts.decryptPassword(host)).thenReturn("synthetic");
        when(ssh.exec(eq(host), anyString(), anyString(), anyInt())).thenReturn(
            new SshExecutor.SshExecResult(0, "root:x:0:0:root:/root:/bin/sh\n@@GROUPS\nroot:x:0:\nlab:x:207:alice,bob\n", "", 1, false, null));
        var service = new RemoteFileMetaService(hosts, ssh, new SshReadGate(1), mock(AuditQueryService.class));
        var names = service.idNames(1L, List.of(0), List.of(0, 207), "operator");
        assertEquals("root", names.users().get("0"));
        assertEquals(java.util.Map.of("0", "root", "207", "lab"), names.groups());
    }

    @Test
    @DisplayName("单引号包裹后，带分号/反引号/换行的文件名不会被 shell 当成第二条命令")
    void shellQuoteEscapesEverything() {
        assertEquals("'a;b'", RemoteFileMetaService.shellQuote("a;b"));
        assertEquals("'a`id`b'", RemoteFileMetaService.shellQuote("a`id`b"));
        // 内部单引号必须断成 '\''，否则会提前闭合
        assertEquals("'it'\\''s'", RemoteFileMetaService.shellQuote("it's"));
        assertEquals("'$(id)'", RemoteFileMetaService.shellQuote("$(id)"));
    }

    @Test
    @DisplayName("rwx 串转八进制：0755 / 0644 / 0700，以及非法输入")
    void octalFromPerms() {
        assertEquals("0755", RemoteFileMetaService.octalFromPerms("drwxr-xr-x"));
        assertEquals("0644", RemoteFileMetaService.octalFromPerms("-rw-r--r--"));
        assertEquals("0700", RemoteFileMetaService.octalFromPerms("-rwx------"));
        assertEquals("0000", RemoteFileMetaService.octalFromPerms("----------"));
        assertEquals("", RemoteFileMetaService.octalFromPerms(null));
        assertEquals("", RemoteFileMetaService.octalFromPerms("rwxr-xr-x"));
    }

    @Test
    @DisplayName("uid 查不到名字时回退成数字，不显示「未知」")
    void nameOrIdFallsBackToNumber() {
        Map<String, String> table = Map.of("0", "root");
        assertEquals("root", RemoteFileMetaService.nameOrId(table, 0));
        assertEquals("1000", RemoteFileMetaService.nameOrId(table, 1000));
        assertEquals("7", RemoteFileMetaService.nameOrId(null, 7));
        assertEquals("8", RemoteFileMetaService.nameOrId(Map.of("8", "  "), 8));
    }

    @Test
    @DisplayName("根目录、系统目录和自定义目录都可以请求统计")
    void sizeCanBeRequestedForAllDirectories() {
        HostService hosts = mock(HostService.class);
        SshExecutor ssh = mock(SshExecutor.class);
        Host host = new Host();
        host.setId(1L);
        when(hosts.require(1L)).thenReturn(host);
        when(hosts.decryptPassword(host)).thenReturn("synthetic");
        when(ssh.exec(eq(host), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(0, "4\t/path\n", "", 1, false, null));
        var meta = new RemoteFileMetaService(hosts, ssh, new SshReadGate(1), mock(AuditQueryService.class));

        for (String path : List.of("/", "/etc", "/etc/nginx", "/usr/lib", "/var/lib", "/custom", "/proc")) {
            var result = meta.dirSize(1L, path, "operator");
            assertEquals(path, result.path());
            assertEquals(4096, result.bytes());
            assertFalse(result.truncated());
        }
        verify(hosts, times(7)).assertCanUse(host, "operator");
    }

    @Test
    @DisplayName("统计失败或返回无效数据时不能当成完整结果")
    void unsuccessfulOrInvalidSizeIsNotComplete() {
        HostService hosts = mock(HostService.class);
        SshExecutor ssh = mock(SshExecutor.class);
        Host host = new Host();
        host.setId(1L);
        when(hosts.require(1L)).thenReturn(host);
        when(hosts.decryptPassword(host)).thenReturn("synthetic");
        when(ssh.exec(eq(host), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(1, "123\n", "", 1, false, null))
            .thenReturn(new SshExecutor.SshExecResult(0, "not-a-number\n", "", 1, false, null))
            .thenReturn(new SshExecutor.SshExecResult(null, "", "", 120000, true, "超时"))
            .thenReturn(new SshExecutor.SshExecResult(0, "-1\n", "", 1, false, null))
            .thenReturn(new SshExecutor.SshExecResult(0, "9223372036854775807\n", "", 1, false, null));
        var meta = new RemoteFileMetaService(hosts, ssh, new SshReadGate(1), mock(AuditQueryService.class));

        for (int i = 0; i < 5; i++) {
            var result = meta.dirSize(1L, "/home", "operator");
            assertTrue(result.truncated());
            assertEquals(-1, result.bytes());
            assertTrue(result.message() != null && !result.message().isBlank());
        }
    }

    @Test
    @DisplayName("目录统计命令可执行、保留退出状态，并安全传递特殊路径")
    void sizeCommandPropagatesFailureAndQuotesPath(@TempDir Path dir) throws Exception {
        Path shell = Files.isExecutable(Path.of("/bin/sh")) ? Path.of("/bin/sh")
            : Path.of("C:/Program Files/Git/bin/bash.exe");
        Assumptions.assumeTrue(Files.isExecutable(shell), "需要可用的 POSIX shell");
        Path fakeDu = dir.resolve("du");
        Files.writeString(fakeDu, "#!/bin/sh\nprintf '%s\\n%s' \"$1\" \"$2\" > received\n"
            + "printf '4\\t%s\\n' \"$2\"\nexit \"$TEST_DU_EXIT\"\n", StandardCharsets.UTF_8);
        fakeDu.toFile().setExecutable(true);

        HostService hosts = mock(HostService.class);
        SshExecutor ssh = mock(SshExecutor.class);
        Host host = new Host();
        host.setId(1L);
        when(hosts.require(1L)).thenReturn(host);
        when(hosts.decryptPassword(host)).thenReturn("synthetic");
        AtomicInteger exit = new AtomicInteger();
        when(ssh.exec(eq(host), anyString(), anyString(), anyInt())).thenAnswer(invocation -> {
            String command = invocation.getArgument(2);
            var process = new ProcessBuilder(shell.toString(), "-c", "PATH=.:$PATH; export PATH; " + command)
                .directory(dir.toFile());
            process.environment().put("TEST_DU_EXIT", String.valueOf(exit.get()));
            Process running = process.start();
            assertTrue(running.waitFor(15, TimeUnit.SECONDS));
            String stdout = new String(running.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String stderr = new String(running.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            return new SshExecutor.SshExecResult(running.exitValue(), stdout, stderr, 1, false, null);
        });
        var meta = new RemoteFileMetaService(hosts, ssh, new SshReadGate(1), mock(AuditQueryService.class));
        String path = "/tmp/it's-$(touch injected);still-a-name";

        var success = meta.dirSize(1L, path, "operator");
        assertFalse(success.truncated());
        assertEquals(4096, success.bytes());
        assertEquals("-skxH\n" + path, Files.readString(dir.resolve("received"), StandardCharsets.UTF_8));
        assertFalse(Files.exists(dir.resolve("injected")));

        exit.set(1);
        var failure = meta.dirSize(1L, path, "operator");
        assertTrue(failure.truncated());
        assertEquals(-1, failure.bytes());

        Files.delete(fakeDu);
        Files.write(dir.resolve("payload"), new byte[16384]);
        Process pwd = new ProcessBuilder(shell.toString(), "-c", "pwd -P").directory(dir.toFile()).start();
        assertTrue(pwd.waitFor(15, TimeUnit.SECONDS));
        assertEquals(0, pwd.exitValue());
        String realPath = new String(pwd.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        var real = meta.dirSize(1L, realPath, "operator");
        assertFalse(real.truncated());
        assertTrue(real.bytes() > 0);
    }

    @Test
    @DisplayName("直接统计目录符号链接时使用目标目录，而非链接本身")
    void sizeFollowsSelectedDirectorySymlink(@TempDir Path dir) throws Exception {
        Path shell = Files.isExecutable(Path.of("/bin/sh")) ? Path.of("/bin/sh")
            : Path.of("C:/Program Files/Git/bin/bash.exe");
        Assumptions.assumeTrue(Files.isExecutable(shell), "需要可用的 POSIX shell");
        Files.createDirectory(dir.resolve("real"));
        Files.write(dir.resolve("real/data"), new byte[16384]);
        Process makeLink = new ProcessBuilder(shell.toString(), "-c", "ln -s real link && test -L link")
            .directory(dir.toFile()).start();
        assertTrue(makeLink.waitFor(15, TimeUnit.SECONDS));
        Assumptions.assumeTrue(makeLink.exitValue() == 0, "当前环境无法创建符号链接");

        Process pwd = new ProcessBuilder(shell.toString(), "-c", "pwd -P").directory(dir.toFile()).start();
        assertTrue(pwd.waitFor(15, TimeUnit.SECONDS));
        assertEquals(0, pwd.exitValue());
        String root = new String(pwd.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();

        HostService hosts = mock(HostService.class);
        SshExecutor ssh = mock(SshExecutor.class);
        Host host = new Host();
        host.setId(1L);
        when(hosts.require(1L)).thenReturn(host);
        when(hosts.decryptPassword(host)).thenReturn("synthetic");
        when(ssh.exec(eq(host), anyString(), anyString(), anyInt())).thenAnswer(invocation -> {
            Process running = new ProcessBuilder(shell.toString(), "-c", invocation.getArgument(2))
                .directory(dir.toFile()).start();
            assertTrue(running.waitFor(15, TimeUnit.SECONDS));
            String stdout = new String(running.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return new SshExecutor.SshExecResult(running.exitValue(), stdout, "", 1, false, null);
        });
        var meta = new RemoteFileMetaService(hosts, ssh, new SshReadGate(1), mock(AuditQueryService.class));
        var target = meta.dirSize(1L, root + "/real", "operator");
        var link = meta.dirSize(1L, root + "/link", "operator");
        assertFalse(target.truncated());
        assertFalse(link.truncated());
        assertTrue(target.bytes() > 0);
        assertEquals(target.bytes(), link.bytes());
    }

    @Test
    @DisplayName("回收站 token 拒绝斜杠与点段，避免拼出回收站之外的路径")
    void trashTokenRejectsPaths() {
        assertEquals("20261113-190000-123-nginx",
            RemoteTrashService.requireTokenForTest("20261113-190000-123-nginx"));
        assertThrows(BizException.class, () -> RemoteTrashService.requireTokenForTest("../etc"));
        assertThrows(BizException.class, () -> RemoteTrashService.requireTokenForTest("/etc/passwd"));
        assertThrows(BizException.class, () -> RemoteTrashService.requireTokenForTest("a/b"));
        assertThrows(BizException.class, () -> RemoteTrashService.requireTokenForTest(".."));
        assertThrows(BizException.class, () -> RemoteTrashService.requireTokenForTest("  "));
    }

    @ParameterizedTest
    @ValueSource(strings = {"nginx", "file-a.zip", "中文 名", "009-test"})
    @DisplayName("回收站里的时间戳前缀能从目录名里剥掉，还原提示显示原名")
    void stripStampWorks(String original) {
        assertEquals(original, RemoteTrashService.stripStampForTest("20261113-190000-123-" + original));
        // 不是我们生成的格式就原样返回，不做猜测
        assertEquals("weird-name", RemoteTrashService.stripStampForTest("weird-name"));
    }

}
