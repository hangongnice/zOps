package com.aiops.ssh;

import com.aiops.config.ExecutionActivity;
import com.aiops.host.Host;
import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.SftpATTRS;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SshExecutorSplitTest {
    private static final String TRUNCATION = "\n...（输出过长已截断）";

    @Test
    void sftpDirectoryListingStopsAtFiveHundredValidEntries() throws Exception {
        var session = mock(Session.class);
        var channel = mock(ChannelSftp.class);
        when(session.openChannel("sftp")).thenReturn(channel);
        var entry = mock(ChannelSftp.LsEntry.class);
        when(entry.getAttrs()).thenReturn(mock(SftpATTRS.class));
        var visited = new java.util.concurrent.atomic.AtomicInteger();
        when(entry.getFilename()).thenAnswer(call -> switch (visited.get()) {
            case 1 -> ".";
            case 2 -> "..";
            default -> "file-" + (visited.get() - 2);
        });
        doAnswer(call -> {
            ChannelSftp.LsEntrySelector selector = call.getArgument(1);
            for (int i = 0; i < 700; i++) {
                visited.incrementAndGet();
                if (selector.select(entry) == ChannelSftp.LsEntrySelector.BREAK) break;
            }
            return null;
        }).when(channel).ls(eq("/fixture"), any(ChannelSftp.LsEntrySelector.class));

        var client = new RemoteFileTransferClient(1000, (host, password, timeout) -> session);
        var result = client.listFiles(new Host(), "fixture", "/fixture");
        assertEquals(500, result.size());
        assertEquals("file-500", result.getLast().get("name"));
        assertEquals(502, visited.get());
        verify(channel, never()).ls("/fixture");
    }

    @Test
    void fingerprintsUseSha256WithoutBase64Padding() throws Exception {
        byte[] wire = Base64.getDecoder().decode(
            "AAAAC3NzaC1lZDI1NTE5AAAAIAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA");
        String expected = "SHA256:"
            + Base64.getEncoder().withoutPadding().encodeToString(
                java.security.MessageDigest.getInstance("SHA-256").digest(wire));
        HostKey key = new HostKey("host", wire);
        assertEquals(expected, SshSessionFactory.fingerprintOf(wire));
        assertEquals(expected, SshSessionFactory.fingerprintOf(key));
        assertEquals(expected, SshExecutor.fingerprintOf(key));
        assertEquals(HostKeyRepository.OK, new SshSessionFactory.PinnedHostKeys(expected).check("host", wire));
        assertEquals(HostKeyRepository.CHANGED,
            new SshSessionFactory.PinnedHostKeys("SHA256:wrong").check("host", wire));
    }

    @Test
    void compatibilityCaptureRetainsItsPackageVisibleKey() throws Exception {
        var capture = new SshExecutor.CapturingHostKeys();
        byte[] wire = Base64.getDecoder().decode(
            "AAAAC3NzaC1lZDI1NTE5AAAAIAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA");
        assertEquals(HostKeyRepository.NOT_INCLUDED, capture.check("host", wire));
        assertNotNull(capture.key);
        assertEquals(SshSessionFactory.fingerprintOf(wire), SshExecutor.fingerprintOf(capture.key));
    }

    @ParameterizedTest
    @CsvSource({
        "UnknownHostKey, 主机指纹校验未通过",
        "Host key has been changed, 主机指纹校验未通过",
        "Auth fail, 认证失败",
        "userauth failed, 认证失败",
        "invalid password, 认证失败",
        "Connection refused, 连接被拒绝",
        "timeout, 连接超时",
        "UnknownHost, 主机名无法解析",
        "other, SSH 连接失败：other"
    })
    void humanErrorsPreserveClassification(String message, String expected) {
        assertTrue(SshSessionFactory.humanError(new JSchException(message)).startsWith(expected));
    }

    @Test
    void nullErrorMessageIsSafe() {
        assertEquals("SSH 连接失败：", SshSessionFactory.humanError(new JSchException()));
    }

    @Test
    void missingFingerprintIsRejectedBeforeResolvingTheHost() {
        Host host = new Host();
        host.setHost("invalid host that must never be resolved");
        for (String fingerprint : Arrays.asList(null, "", "  ")) {
            host.setHostKeyFp(fingerprint);
            JSchException error = assertThrows(JSchException.class,
                () -> new SshSessionFactory(100).openSession(host, "unused", null));
            assertTrue(error.getMessage().contains("指纹"));
        }
    }

    @Test
    void boundedOutputCapsBothWriteOverloadsAndPreservesBinaryBytes() {
        var output = new CommandChannelRunner.BoundedOutputStream(3);
        output.write('a');
        output.write(new byte[]{'x', 'b', 'c', 'd'}, 1, 3);
        output.write('e');
        assertArrayEquals(new byte[]{'a', 'b', 'c'}, output.bytes());
        assertTrue(output.isTruncated());
        assertEquals("abc" + TRUNCATION, output.text());
    }

    @Test
    void exactOutputLimitIsNotTruncatedUntilAnotherByteArrives() {
        var output = new CommandChannelRunner.BoundedOutputStream(2);
        output.write('a');
        output.write('b');
        assertFalse(output.isTruncated());
        assertEquals("ab", output.text());
        output.write('c');
        assertTrue(output.isTruncated());
        assertEquals("ab" + TRUNCATION, output.text());
    }

    @ParameterizedTest
    @ValueSource(strings = {"é", "中", "🚀"})
    void boundedOutputDropsOnlyIncompleteUtf8Suffix(String character) {
        byte[] bytes = ("a" + character + "z").getBytes(StandardCharsets.UTF_8);
        int width = character.getBytes(StandardCharsets.UTF_8).length;
        for (int length = 1; length < width; length++) {
            var output = new CommandChannelRunner.BoundedOutputStream(1 + length);
            for (byte value : bytes) output.write(value);
            assertEquals("a" + TRUNCATION, output.text());
            assertEquals(1 + length, output.bytes().length);
        }
        var complete = new CommandChannelRunner.BoundedOutputStream(1 + width);
        complete.write(bytes, 0, bytes.length);
        assertEquals("a" + character + TRUNCATION, complete.text());
    }

    @Test
    void runnerTruncatePreservesUtf8BoundaryAndFacadeBehavior() {
        String prefix = "a".repeat(CommandChannelRunner.MAX_OUTPUT_BYTES - 1);
        String input = prefix + "🚀";
        assertEquals(prefix + TRUNCATION, CommandChannelRunner.truncate(input));
        assertEquals(CommandChannelRunner.truncate(input), new SshExecutor().truncate(input));
        assertEquals("", CommandChannelRunner.truncate(null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"upload", "download", "compress", "extract", "trash-origin", "trash-restore",
        "trash-put", "trash-purge", "move", "copy", "remove", "mkdir"})
    void secureFileCommandAcceptsOnlyKnownActions(String action) {
        String command = RemoteFileTransferClient.secureFileCommand(action, List.of("/tmp/file"));
        assertTrue(command.startsWith("python3 -c 'import base64;exec(base64.b64decode(\""));
        assertTrue(command.endsWith("'" + action + "' '/tmp/file'"));
        assertEquals(command, SshExecutor.secureFileCommand(action, List.of("/tmp/file")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "UPLOAD", "exec", "upload; id", "upload\0"})
    void secureFileCommandRejectsUnsupportedActions(String action) {
        assertThrows(IllegalArgumentException.class,
            () -> RemoteFileTransferClient.secureFileCommand(action, List.of()));
    }

    @Test
    void secureFileCommandRejectsNullBytesAndNullArguments() {
        for (String path : Arrays.asList(null, "/tmp/a\0b")) {
            assertThrows(IllegalArgumentException.class,
                () -> RemoteFileTransferClient.secureFileCommand("download", Arrays.asList(path)));
        }
    }

    @Test
    void shellQuotingContainsQuotesSpacesNewlinesAndShellSyntax() {
        String path = "/tmp/a'b $(id); `whoami`\nfile";
        assertTrue(RemoteFileTransferClient.secureFileCommand("copy", List.of(path, ""))
            .endsWith("'copy' '/tmp/a'\\''b $(id); `whoami`\nfile' ''"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void springInjectsTimeoutsAndOptionalActivity(boolean withActivity) throws Exception {
        var activity = mock(ExecutionActivity.class);
        var permit = mock(ExecutionActivity.Permit.class);
        when(activity.begin()).thenReturn(permit);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("ssh-test",
                Map.of("aiops.ssh.connect-timeout-ms", "4321", "aiops.ssh.exec-timeout-seconds", "7")));
            context.register(SshExecutor.class);
            context.registerBean(com.aiops.security.SecurityService.class, () -> mock(com.aiops.security.SecurityService.class));
            if (withActivity) context.registerBean(ExecutionActivity.class, () -> activity);
            context.refresh();
            SshExecutor ssh = spy(context.getBean(SshExecutor.class));
            assertEquals(7, ssh.defaultExecTimeoutSeconds());
            Session session = mock(Session.class);
            ChannelExec channel = mock(ChannelExec.class);
            Host host = new Host();
            doReturn(session).when(ssh).openSession(eq(host), eq("unused"), any());
            when(session.openChannel("exec")).thenReturn(channel);
            when(channel.getInputStream()).thenReturn(new ByteArrayInputStream(new byte[0]));
            when(channel.isClosed()).thenReturn(true);
            when(channel.getExitStatus()).thenReturn(0);
            assertTrue(ssh.exec(host, "unused", "true").isSuccess());
            verify(channel).connect(4321);
            verify(ssh).exec(host, "unused", "true", 7);
            verify(session).disconnect();
            if (withActivity) {
                verify(activity).begin();
                verify(permit).close();
            } else {
                assertNull(ReflectionTestUtils.getField(ssh, "modeActivity"));
            }
        }
    }

    @Test
    void fileTransferUsesOverriddenFacadeSessionAndInjectedTimeout() throws Exception {
        Session session = mock(Session.class);
        ChannelExec channel = mock(ChannelExec.class);
        class TestExecutor extends SshExecutor {
            @Override
            Session openSession(Host host, String password, ExecCancellation cancellation) {
                return session;
            }
        }
        var ssh = new TestExecutor();
        ReflectionTestUtils.setField(ssh, "connectTimeoutMs", 1234);
        when(session.openChannel("exec")).thenReturn(channel);
        when(channel.isClosed()).thenReturn(true);
        when(channel.getExitStatus()).thenReturn(0);
        assertArrayEquals(new byte[0], ssh.downloadFile(new Host(), "unused", "/tmp/file", 1024));
        verify(channel).connect(1234);
        verify(channel).disconnect();
        verify(session).disconnect();
    }
}
