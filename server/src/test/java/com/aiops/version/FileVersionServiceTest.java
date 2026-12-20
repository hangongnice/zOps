package com.aiops.version;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.config.FileStorageService;
import com.aiops.deploy.DeployGrantService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.UserRepositories;
import com.aiops.ssh.SshExecutor;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.util.zip.ZipInputStream;
import java.io.ByteArrayInputStream;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FileVersionServiceTest {
    @TempDir Path folder;
    HostService hosts = mock(HostService.class);
    DeployGrantService grants = mock(DeployGrantService.class);
    UserRepositories.UserRepo users = mock(UserRepositories.UserRepo.class);
    SshExecutor ssh = mock(SshExecutor.class);
    AuditQueryService audit = mock(AuditQueryService.class);
    Host host = new Host();
    SysUser user = new SysUser();
    FileVersionService service;
    AtomicInteger changes = new AtomicInteger();
    AtomicInteger revision = new AtomicInteger();
    @BeforeEach void setup() {
        host.setId(1L); host.setName("test"); user.setUsername("tester");
        when(hosts.require(1L)).thenReturn(host);
        when(users.findByUsername("tester")).thenReturn(Optional.of(user));
        when(grants.canMakeChanges(user, 1L)).thenReturn(true);
        when(hosts.decryptPassword(host)).thenReturn("unused");
        FileStorageService storage = mock(FileStorageService.class);
        when(storage.root()).thenReturn(folder.resolve("uploads"));
        service = new FileVersionService(hosts, grants, users, ssh, audit, JsonMapper.builder().build(), storage);
        when(ssh.exec(eq(host), anyString(), anyString(), anyInt())).thenAnswer(call -> {
            String command = call.getArgument(2);
            String args = command.substring(command.lastIndexOf(" '") + 2, command.length() - 1);
            String input = new String(Base64.getDecoder().decode(args), java.nio.charset.StandardCharsets.UTF_8);
            String output = input.contains("\"snapshot\"") ? "{\"fingerprint\":\"" + hash(manifest()) + "\",\"files\":1,\"bytes\":" + payload().length + ",\"missing\":[]}" : "ok";
            return new SshExecutor.SshExecResult(0, output, "", 1, false, null);
        });
        when(ssh.downloadFile(eq(host), anyString(), anyString(), anyInt())).thenAnswer(call -> archive());
    }
    byte[] payload() { return ("copy" + revision.get()).getBytes(StandardCharsets.UTF_8); }
    static String hash(byte[] value) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value)); }
    byte[] manifest() throws Exception {
        return ("{\"roots\":[\"/opt/app\"],\"missing\":[],\"entries\":[{\"type\":\"file\",\"key\":\"data/0\",\"size\":" + payload().length + ",\"sha256\":\"" + hash(payload()) + "\"}]}").getBytes(StandardCharsets.UTF_8);
    }
    byte[] archive() throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("data/0")); zip.write(payload()); zip.closeEntry();
            zip.putNextEntry(new ZipEntry("manifest.json")); zip.write(manifest()); zip.closeEntry();
        }
        return bytes.toByteArray();
    }
    @Test void rejectsDangerousAndOverlappingScopesBeforeConnecting() {
        for (var paths : List.of(List.of("/"), List.of("/var/lib/mysql"), List.of("/etc"), List.of("/tmp/../etc/nginx"), List.of("/opt/app", "/opt/app/config"))) {
            assertThrows(BizException.class, () -> service.configure(1L, "tester", new FileVersionService.Policy(true, paths)));
        }
        verifyNoInteractions(ssh);
    }
    @Test void readonlyMemberCannotReadConfigureCreateRestoreOrDeleteBackups() {
        when(grants.canMakeChanges(user, 1L)).thenReturn(false);
        assertThrows(BizException.class, () -> service.state(1L, "tester"));
        assertThrows(BizException.class, () -> service.configure(1L, "tester", new FileVersionService.Policy(true, List.of("/opt/app"))));
        assertThrows(BizException.class, () -> service.create(1L, "tester", "save"));
        assertThrows(BizException.class, () -> service.restore(1L, "tester", "bad", "恢复文件"));
        assertThrows(BizException.class, () -> service.delete(1L, "tester", "bad"));
        verifyNoInteractions(ssh);
    }
    @Test void failedBackupStopsAiWriteAndSuccessfulCopiesAreReusedOnlyAfterHashCheck() throws Exception {
        service.configure(1L, "tester", new FileVersionService.Policy(true, List.of("/opt/app")));
        revision.incrementAndGet();
        when(ssh.downloadFile(eq(host), anyString(), anyString(), anyInt())).thenThrow(new IllegalStateException("disk full"));
        assertThrows(BizException.class, () -> service.beforeAiWrite(host, "tester", 12L, changes::incrementAndGet));
        assertEquals(0, changes.get());
        when(ssh.downloadFile(eq(host), anyString(), anyString(), anyInt())).thenAnswer(call -> archive());
        service.beforeAiWrite(host, "tester", 12L, changes::incrementAndGet);
        service.beforeAiWrite(host, "tester", 12L, changes::incrementAndGet);
        assertEquals(2, changes.get());
        var versions = service.state(1L, "tester").versions();
        assertEquals(2, versions.size()); assertEquals("AI", versions.getFirst().source()); assertEquals(12L, versions.getFirst().sessionId());
        Files.writeString(folder.resolve("uploads/.file-versions/1/" + versions.getFirst().id() + ".zip"), "damaged");
        assertThrows(BizException.class, () -> service.beforeAiWrite(host, "tester", 12L, changes::incrementAndGet));
        assertEquals(2, changes.get());
        assertThrows(BizException.class, () -> service.restore(1L, "tester", versions.getFirst().id(), "恢复文件"));
        verify(ssh, never()).uploadFile(any(), anyString(), anyString(), any(), anyLong());
    }
    @Test void manualAndRestoreRequireExplicitScopeAndConfirmation() {
        assertThrows(BizException.class, () -> service.create(1L, "tester", "save"));
        assertThrows(BizException.class, () -> service.restore(1L, "tester", "../../secret", "no"));
        verifyNoInteractions(ssh);
    }
    @Test void enablingProtectionRequiresASuccessfulBaseline() {
        when(ssh.downloadFile(eq(host), anyString(), anyString(), anyInt())).thenThrow(new IllegalStateException("disk full"));
        assertThrows(BizException.class, () -> service.configure(1L, "tester", new FileVersionService.Policy(true, List.of("/opt/app"))));
        assertFalse(service.state(1L, "tester").policy().enabled());
        assertTrue(service.state(1L, "tester").versions().isEmpty());
    }
    @Test void emptyOrMissingProtectionScopeCannotBeEnabled() {
        when(ssh.exec(eq(host), anyString(), anyString(), anyInt())).thenReturn(new SshExecutor.SshExecResult(0, "{\"fingerprint\":\"empty\",\"files\":0,\"bytes\":0,\"missing\":[\"/opt/missing\"]}", "", 1, false, null));
        assertThrows(BizException.class, () -> service.configure(1L, "tester", new FileVersionService.Policy(true, List.of("/opt/missing"))));
        assertFalse(service.state(1L, "tester").policy().enabled());
        verify(ssh, never()).downloadFile(any(), anyString(), anyString(), anyInt());
    }
    @Test void auditFailureKeepsCommittedArchiveAndStopsAiWrite() throws Exception {
        service.configure(1L, "tester", new FileVersionService.Policy(true, List.of("/opt/app")));
        revision.incrementAndGet();
        doThrow(new IllegalStateException("audit unavailable")).when(audit)
            .recordForHost(eq(host), eq("tester"), contains("创建文件版本 "), eq("FILE_VERSION"), eq(true), any(), any(), any(), any(), anyLong());
        assertThrows(RuntimeException.class, () -> service.beforeAiWrite(host, "tester", 12L, changes::incrementAndGet));
        assertEquals(0, changes.get());
        var versions = service.state(1L, "tester").versions();
        assertEquals(2, versions.size());
        assertTrue(Files.isRegularFile(folder.resolve("uploads/.file-versions/1/" + versions.getFirst().id() + ".zip")));
        assertEquals("AUDIT_PENDING", service.state(1L, "tester").versionStatuses().get(versions.getFirst().id()));
    }
    @Test void restoreWorksWhenLegacyHostAlreadyHasFiftyOrdinaryCopies() throws Exception {
        service.configure(1L, "tester", new FileVersionService.Policy(true, List.of("/opt/app")));
        var first = service.state(1L, "tester").versions().getFirst();
        for (int i = 0; i < 48; i++) service.create(1L, "tester", "save");
        assertThrows(BizException.class, () -> service.create(1L, "tester", "ordinary limit"));
        var dir = folder.resolve("uploads/.file-versions/1");
        String extra = java.util.UUID.randomUUID().toString();
        Files.copy(dir.resolve(first.id() + ".zip"), dir.resolve(extra + ".zip"));
        Files.writeString(dir.resolve(extra + ".json"), Files.readString(dir.resolve(first.id() + ".json")).replace(first.id(), extra));
        assertEquals(50, service.state(1L, "tester").versions().size());
        service.restore(1L, "tester", first.id(), "恢复文件");
        service.restore(1L, "tester", first.id(), "恢复文件");
        assertEquals(51, service.state(1L, "tester").versions().size());
        assertEquals(1, service.state(1L, "tester").versions().stream().filter(v -> v.source().equals("BEFORE_RESTORE")).count());
        verify(ssh, times(2)).uploadFile(any(), anyString(), anyString(), any(), anyLong());
    }
    @Test void restoreAuditFailureIsRecoverableWithoutRepeatingRestore() {
        var selected = service.configure(1L, "tester", new FileVersionService.Policy(true, List.of("/opt/app"))).versions().getFirst();
        doThrow(new IllegalStateException("synthetic audit outage")).when(audit)
            .recordForHost(eq(host), eq("tester"), contains("恢复文件版本 " + selected.id()), anyString(), eq(true), any(), any(), any(), any(), anyLong());
        assertTrue(service.restore(1L, "tester", selected.id(), "恢复文件").auditPending());
        String operation = service.state(1L, "tester").pendingRestoreAuditId();
        assertNotNull(operation);
        assertTrue(service.restore(1L, "tester", selected.id(), "恢复文件").auditPending());
        verify(ssh, times(1)).uploadFile(any(), anyString(), anyString(), any(), anyLong());
        verify(audit, never()).recordForHost(any(), anyString(), contains("恢复文件版本"), anyString(), eq(false), any(), any(), any(), any(), anyLong());

        FileStorageService storage = mock(FileStorageService.class);
        when(storage.root()).thenReturn(folder.resolve("uploads"));
        var restarted = new FileVersionService(hosts, grants, users, ssh, audit, JsonMapper.builder().build(), storage);
        when(audit.hasFileVersionAction(startsWith("恢复文件版本"))).thenReturn(true);
        restarted.retryRestoreAudit(1L, "tester", operation);
        restarted.retryRestoreAudit(1L, "tester", operation);
        assertNull(restarted.state(1L, "tester").pendingRestoreAuditId());
        verify(ssh, times(1)).uploadFile(any(), anyString(), anyString(), any(), anyLong());
    }

    @Test void interruptedRestorePreventsReplayUntilOperatorHasCheckedTheHost() throws Exception {
        var selected = service.configure(1L, "tester", new FileVersionService.Policy(true, List.of("/opt/app"))).versions().getFirst();
        doThrow(new IllegalStateException("injected")).when(audit)
            .recordForHost(eq(host), eq("tester"), contains("恢复文件版本 " + selected.id()), anyString(), eq(true), any(), any(), any(), any(), anyLong());
        assertTrue(service.restore(1L, "tester", selected.id(), "恢复文件").auditPending());
        Path dir = folder.resolve("uploads/.file-versions/1");
        Files.move(dir.resolve("restore-audit.json"), dir.resolve("restore-attempt.json"));
        String operation = service.state(1L, "tester").unconfirmedRestoreId();
        assertNotNull(operation);
        assertThrows(BizException.class, () -> service.restore(1L, "tester", selected.id(), "恢复文件"));
        service.acknowledgeInterruptedRestore(1L, "tester", operation);
        assertNull(service.state(1L, "tester").unconfirmedRestoreId());
        verify(ssh, times(1)).uploadFile(any(), anyString(), anyString(), any(), anyLong());
        verify(audit).recordForHost(eq(host), eq("tester"), contains("核对中断的恢复"), anyString(), eq(true), contains("未确认"), any(), any(), any(), anyLong());
    }

    @Test void pendingAuditIsDeduplicatedAfterRestart() {
        service.configure(1L, "tester", new FileVersionService.Policy(true, List.of("/opt/app")));
        revision.incrementAndGet();
        doThrow(new IllegalStateException("commit result unknown")).when(audit)
            .recordForHost(eq(host), eq("tester"), contains("创建文件版本 "), eq("FILE_VERSION"), eq(true), any(), any(), any(), any(), anyLong());
        assertThrows(BizException.class, () -> service.beforeAiWrite(host, "tester", 12L, changes::incrementAndGet));
        String pendingId = service.state(1L, "tester").versions().getFirst().id();
        reset(audit);
        when(audit.hasFileVersionCreation(pendingId)).thenReturn(true);
        FileStorageService storage = mock(FileStorageService.class);
        when(storage.root()).thenReturn(folder.resolve("uploads"));
        service = new FileVersionService(hosts, grants, users, ssh, audit, JsonMapper.builder().build(), storage);
        service.beforeAiWrite(host, "tester", 12L, changes::incrementAndGet);
        assertEquals(1, changes.get());
        assertEquals("OK", service.state(1L, "tester").versionStatuses().get(pendingId));
        verify(audit, never()).recordForHost(eq(host), anyString(), eq("[文件版本] 创建文件版本 " + pendingId), anyString(), anyBoolean(), any(), any(), any(), any(), anyLong());
    }
    @Test void badEntriesDoNotHideHealthyCopies() throws Exception {
        service.configure(1L, "tester", new FileVersionService.Policy(true, List.of("/opt/app")));
        var healthy = service.state(1L, "tester").versions().getFirst();
        var dir = folder.resolve("uploads/.file-versions/1");
        String broken = java.util.UUID.randomUUID().toString();
        String orphan = java.util.UUID.randomUUID().toString();
        Files.writeString(dir.resolve(broken + ".json"), "invalid");
        Files.writeString(dir.resolve(orphan + ".zip"), "orphan");
        var state = service.state(1L, "tester");
        assertEquals("OK", state.versionStatuses().get(healthy.id()));
        assertEquals("INVALID_RECORD", state.versionStatuses().get(broken));
        assertEquals("ORPHAN_ARCHIVE", state.versionStatuses().get(orphan));
        service.restore(1L, "tester", healthy.id(), "恢复文件");
        service.delete(1L, "tester", broken);
        service.delete(1L, "tester", orphan);
    }
    @Test void invalidDownloadedArchiveStopsBeforePublishingOrWriting() {
        service.configure(1L, "tester", new FileVersionService.Policy(true, List.of("/opt/app")));
        revision.incrementAndGet();
        when(ssh.downloadFile(eq(host), anyString(), anyString(), anyInt())).thenReturn("not a zip".getBytes(StandardCharsets.UTF_8));
        assertThrows(BizException.class, () -> service.beforeAiWrite(host, "tester", 12L, changes::incrementAndGet));
        assertEquals(0, changes.get());
        assertEquals(1, service.state(1L, "tester").versions().size());
    }
    @Test void exportContainsValidatedOriginalManifestAndArchive() throws Exception {
        service.configure(1L, "tester", new FileVersionService.Policy(true, List.of("/opt/app")));
        var saved = service.state(1L, "tester").versions().getFirst();
        byte[] exported = service.export(1L, "tester", saved.id());
        try (var zip = new ZipInputStream(new ByteArrayInputStream(exported))) {
            assertEquals(saved.id() + ".json", zip.getNextEntry().getName());
            assertArrayEquals(Files.readAllBytes(folder.resolve("uploads/.file-versions/1/" + saved.id() + ".json")), zip.readAllBytes());
            assertEquals(saved.id() + ".zip", zip.getNextEntry().getName());
            assertArrayEquals(Files.readAllBytes(folder.resolve("uploads/.file-versions/1/" + saved.id() + ".zip")), zip.readAllBytes());
        }
        when(grants.canMakeChanges(user, 1L)).thenReturn(false);
        assertThrows(BizException.class, () -> service.export(1L, "tester", saved.id()));
    }
    @Test void emptyCurrentScopeIsStillProtectedBeforeRestore() throws Exception {
        service.configure(1L, "tester", new FileVersionService.Policy(true, List.of("/opt/app")));
        var saved = service.state(1L, "tester").versions().getFirst();
        byte[] emptyManifest = "{\"roots\":[\"/opt/app\"],\"missing\":[\"/opt/app\"],\"entries\":[]}".getBytes(StandardCharsets.UTF_8);
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) { zip.putNextEntry(new ZipEntry("manifest.json")); zip.write(emptyManifest); zip.closeEntry(); }
        when(ssh.exec(eq(host), anyString(), anyString(), anyInt())).thenAnswer(call -> {
            String command = call.getArgument(2);
            String args = command.substring(command.lastIndexOf(" '") + 2, command.length() - 1);
            String input = new String(Base64.getDecoder().decode(args), StandardCharsets.UTF_8);
            String output = input.contains("\"snapshot\"") ? "{\"fingerprint\":\"" + hash(emptyManifest) + "\",\"files\":0,\"bytes\":0,\"missing\":[\"/opt/app\"]}" : "ok";
            return new SshExecutor.SshExecResult(0, output, "", 1, false, null);
        });
        when(ssh.downloadFile(eq(host), anyString(), anyString(), anyInt())).thenReturn(bytes.toByteArray());
        service.restore(1L, "tester", saved.id(), "恢复文件");
        var protection = service.state(1L, "tester").versions().stream().filter(v -> v.source().equals("BEFORE_RESTORE")).findFirst().orElseThrow();
        assertEquals(0, protection.files());
        assertEquals(List.of("/opt/app"), protection.missing());
    }
    @Test void archiveAndManifestWriteFailuresLeaveNoPublishedVersion() throws Exception {
        service.configure(1L, "tester", new FileVersionService.Policy(true, List.of("/opt/app")));
        Path dir = folder.resolve("uploads/.file-versions/1");
        for (String suffix : List.of(".zip.tmp", ".json.tmp")) {
            var id = java.util.UUID.randomUUID();
            Files.createDirectory(dir.resolve(id + suffix));
            try (var uuids = mockStatic(java.util.UUID.class, CALLS_REAL_METHODS)) {
                uuids.when(java.util.UUID::randomUUID).thenReturn(id);
                assertThrows(BizException.class, () -> service.create(1L, "tester", "save"));
            }
            assertFalse(Files.exists(dir.resolve(id + ".json")));
            assertFalse(Files.exists(dir.resolve(id + ".zip")));
            assertFalse(Files.exists(dir.resolve(id + ".audit-pending")));
        }
        service.create(1L, "tester", "save");
        assertEquals(2, service.state(1L, "tester").versions().size());
    }
    @Test void failedPreRestoreCaptureNeverUploadsSelectedArchive() {
        service.configure(1L, "tester", new FileVersionService.Policy(true, List.of("/opt/app")));
        var saved = service.state(1L, "tester").versions().getFirst();
        when(ssh.downloadFile(eq(host), anyString(), anyString(), anyInt())).thenThrow(new IllegalStateException("disk full"));
        assertThrows(BizException.class, () -> service.restore(1L, "tester", saved.id(), "恢复文件"));
        verify(ssh, never()).uploadFile(any(), anyString(), anyString(), any(), anyLong());
    }
    @Test void fullLegacyByteQuotaReportsShortfallWithoutRemoteWrite() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        service.configure(1L, "tester", new FileVersionService.Policy(true, List.of("/opt/app")));
        var saved = service.state(1L, "tester").versions().getFirst();
        Path sparse = folder.resolve("uploads/.file-versions/1/" + java.util.UUID.randomUUID() + ".zip");
        Files.createFile(sparse);
        try {
            var setSparse = new ProcessBuilder("fsutil", "sparse", "setflag", sparse.toString()).redirectErrorStream(true).start();
            String setting = new String(setSparse.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            org.junit.jupiter.api.Assumptions.assumeTrue(setSparse.waitFor() == 0, setting);
            try (var file = new java.io.RandomAccessFile(sparse.toFile(), "rw")) { file.setLength(2L * 1024 * 1024 * 1024); }
            var ranges = new ProcessBuilder("fsutil", "sparse", "queryrange", sparse.toString()).redirectErrorStream(true).start();
            String allocated = new String(ranges.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(0, ranges.waitFor());
            assertTrue(allocated.isBlank(), "稀疏探针不应分配物理数据区间：" + allocated);
            BizException error = assertThrows(BizException.class, () -> service.restore(1L, "tester", saved.id(), "恢复文件"));
            assertTrue(error.getMessage().contains("还需释放至少"));
            verify(ssh, never()).uploadFile(any(), anyString(), anyString(), any(), anyLong());
        } finally { Files.deleteIfExists(sparse); }
    }

    @Test void checksWritableScopeAndRejectsEmptyOrManualOnly() {
        assertFalse(service.checkProtection(user).ready());
        assertThrows(BizException.class, service::requireGlobalProtection);
        Host second = new Host();
        second.setId(2L);
        when(hosts.listVisibleSummaries("tester")).thenReturn(List.of(host, second).stream()
            .map(row -> new com.aiops.host.HostSummaryRow(row.getId(), row.getName(), row.getHost(), row.getPort(), row.getStatus(), row.getOsDesc(), row.getLastCheckAt())).toList());
        service.configure(1L, "tester", new FileVersionService.Policy(false, List.of("/opt/app")));
        assertEquals(1L, service.checkProtection(user).hostId());
        service.configure(1L, "tester", new FileVersionService.Policy(true, List.of("/opt/app")));
        assertTrue(service.checkProtection(user).ready());
        when(grants.canMakeChanges(user, 2L)).thenReturn(true);
        assertEquals(2L, service.checkProtection(user).hostId());
    }
}
