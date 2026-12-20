package com.aiops.ops.terminal;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.aiops.repo.AuditRepositories;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 终端录像：落盘格式、索引回写、上限截断与回放读取。 */
class TerminalRecordingServiceTest {

    /** 保存被持久化的那一行，模拟 save 之后 id 回填。 */
    private static AuditRepositories.TerminalRecordingRepo repoWithVersionedRows(
            AtomicReference<TerminalRecording> saved) {
        AuditRepositories.TerminalRecordingRepo repo =
            mock(AuditRepositories.TerminalRecordingRepo.class);
        when(repo.save(any(TerminalRecording.class))).thenAnswer(inv -> {
            TerminalRecording r = inv.getArgument(0);
            if (r.getId() == null) {
                r.setId(7L);
            }
            saved.set(r);
            return r;
        });
        when(repo.findById(7L)).thenAnswer(inv -> Optional.ofNullable(saved.get()));
        return repo;
    }

    private static com.aiops.config.SystemConfigService configOn() {
        com.aiops.config.SystemConfigService config =
            mock(com.aiops.config.SystemConfigService.class);
        when(config.fortressRecording()).thenReturn(true);
        return config;
    }

    @Test
    void recordingIsOffWhenFortressSwitchIsClosed(@TempDir Path dir) {
        AtomicReference<TerminalRecording> saved = new AtomicReference<>();
        AuditRepositories.TerminalRecordingRepo repo = repoWithVersionedRows(saved);
        // 默认配置（未开启轻堡垒机）→ 不落盘、不建索引
        TerminalRecordingService service = new TerminalRecordingService(
            repo, mock(com.aiops.config.SystemConfigService.class), dir.toString(), 1024 * 1024, 30);

        TerminalRecordingService.Recorder rec = service.start(
            "ws-off", "alice", 1L, "web-01", null, 80, 24);
        rec.output("secret\r\n");
        rec.close(TerminalRecording.STATUS_COMPLETED, null);

        assertEquals(false, Files.exists(dir.resolve(LocalDate.now().toString()).resolve("ws-off.jsonl")));
        assertEquals(null, saved.get(), "开关关闭时不应写索引");
    }

    @Test
    void recordsHeaderOutputResizeAndClose(@TempDir Path dir) throws Exception {
        AtomicReference<TerminalRecording> saved = new AtomicReference<>();
        AuditRepositories.TerminalRecordingRepo repo = repoWithVersionedRows(saved);
        TerminalRecordingService service =
            new TerminalRecordingService(repo, configOn(), dir.toString(), 1024 * 1024, 30);

        TerminalRecordingService.Recorder rec = service.start(
            "ws-1", "alice", 1L, "web-01", "10.0.0.9", 80, 24);
        rec.output("hello\r\n");
        rec.resize(100, 30);
        rec.output("world\r\n");
        rec.close(TerminalRecording.STATUS_COMPLETED, null);

        Path file = dir.resolve(LocalDate.now().toString()).resolve("ws-1.jsonl");
        assertTrue(Files.exists(file), "录像文件应存在：" + file);
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        assertEquals(4, lines.size(), "header + 2 段输出 + 1 次 resize");
        assertTrue(lines.get(0).contains("\"type\":\"header\""));
        assertTrue(lines.get(1).contains("hello"));
        assertTrue(lines.get(2).contains("\"r\":"), "resize 事件： " + lines.get(2));

        TerminalRecording row = saved.get();
        assertEquals(TerminalRecording.STATUS_COMPLETED, row.getStatus());
        assertEquals(2, row.getEventCount());
        assertTrue(row.getSizeBytes() > 0);
        assertTrue(row.getDurationMs() >= 0);
        assertTrue(row.getEndedAt() != null);
    }

    @Test
    void encryptedRecordingDoesNotExposePlaintextAndCanBeReplayed(@TempDir Path dir) throws Exception {
        AtomicReference<TerminalRecording> saved = new AtomicReference<>();
        TerminalRecordingService service = new TerminalRecordingService(
            repoWithVersionedRows(saved), configOn(), dir.toString(), 1024 * 1024, 30);
        var jwt = new com.aiops.config.AppProperties.Jwt();
        jwt.setSecret("unit-test-signing-secret-at-least-32-characters");
        var credential = new com.aiops.config.AppProperties.Credential();
        credential.setKey("fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210");
        service.setCrypto(new com.aiops.security.SecurityService(jwt, credential));
        var rec = service.start("ws-encrypted", "alice", 1L, "web", null, 80, 24);
        rec.output("synthetic sensitive output");
        rec.close(TerminalRecording.STATUS_COMPLETED, null);
        String disk = Files.readString(dir.resolve(LocalDate.now().toString()).resolve("ws-encrypted.jsonl"));
        assertTrue(disk.startsWith("enc1:"));
        assertTrue(!disk.contains("synthetic sensitive output"));
        assertTrue(service.detail(7L, 100).get("events").toString().contains("synthetic sensitive output"));
    }

    @Test
    void stopsAtSizeLimitAndMarksTruncated(@TempDir Path dir) {
        AtomicReference<TerminalRecording> saved = new AtomicReference<>();
        AuditRepositories.TerminalRecordingRepo repo = repoWithVersionedRows(saved);
        // 上限 1 字节：第一条输出写入后，后续输出触发截断标记
        TerminalRecordingService service =
            new TerminalRecordingService(repo, configOn(), dir.toString(), 1, 30);

        TerminalRecordingService.Recorder rec = service.start(
            "ws-2", "bob", 2L, "db-01", null, 80, 24);
        rec.output("first");
        rec.output("second");
        rec.close(TerminalRecording.STATUS_COMPLETED, null);

        assertEquals(TerminalRecording.STATUS_TRUNCATED, saved.get().getStatus());
        assertEquals(0, saved.get().getEventCount(), "超过上限后不再记录输出事件");
    }

    @Test
    void detailReturnsEventsAndMetadata(@TempDir Path dir) {
        AtomicReference<TerminalRecording> saved = new AtomicReference<>();
        AuditRepositories.TerminalRecordingRepo repo = repoWithVersionedRows(saved);
        TerminalRecordingService service =
            new TerminalRecordingService(repo, configOn(), dir.toString(), 1024 * 1024, 30);

        TerminalRecordingService.Recorder rec = service.start(
            "ws-3", "carol", 3L, "app-01", null, 80, 24);
        rec.output("$ uptime\r\n");
        rec.close(TerminalRecording.STATUS_COMPLETED, null);

        Map<String, Object> detail = service.detail(7L, 100);
        Map<?, ?> metadata = (Map<?, ?>) detail.get("recording");
        assertEquals(saved.get().getId(), metadata.get("id"));
        assertEquals("carol", metadata.get("username"));
        assertFalse(metadata.containsKey("filePath"));
        @SuppressWarnings("unchecked")
        List<String> events = (List<String>) detail.get("events");
        assertEquals(2, events.size());
        assertTrue(events.get(1).contains("uptime"));
        assertEquals(false, detail.get("eventsTruncated"));
    }

    @Test
    void detailDropsTornLinesFromCrashedWrite(@TempDir Path dir) throws Exception {
        AtomicReference<TerminalRecording> saved = new AtomicReference<>();
        AuditRepositories.TerminalRecordingRepo repo = repoWithVersionedRows(saved);
        TerminalRecordingService service =
            new TerminalRecordingService(repo, configOn(), dir.toString(), 1024 * 1024, 30);

        TerminalRecordingService.Recorder rec = service.start(
            "ws-torn", "erin", 5L, "lb-01", null, 80, 24);
        rec.output("full line\r\n");
        rec.close(TerminalRecording.STATUS_COMPLETED, null);

        // 模拟进程崩溃时的半行写入：往录像文件末尾追加一段残缺 JSON。
        // 回放端按行 JSON.parse，残行必然失败 —— detail 必须在读取时把它丢掉。
        Path file = dir.resolve(saved.get().getFilePath()).normalize();
        try (var out = Files.newOutputStream(file, java.nio.file.StandardOpenOption.APPEND)) {
            out.write("{\"t\":999,\"o\":\"half line without clos"
                .getBytes(StandardCharsets.UTF_8));
        }

        Map<String, Object> detail = service.detail(7L, 100);
        @SuppressWarnings("unchecked")
        List<String> events = (List<String>) detail.get("events");
        assertEquals(2, events.size(), "半行写入应被丢弃，完整行原样保留");
        assertTrue(events.stream().noneMatch(e -> e.contains("half line")),
            "残缺 JSON 不得进入回放事件流");
    }

    @Test
    void forceCloseWinsOverNormalStatus(@TempDir Path dir) {
        AtomicReference<TerminalRecording> saved = new AtomicReference<>();
        AuditRepositories.TerminalRecordingRepo repo = repoWithVersionedRows(saved);
        TerminalRecordingService service =
            new TerminalRecordingService(repo, configOn(), dir.toString(), 1024 * 1024, 30);

        TerminalRecordingService.Recorder rec = service.start(
            "ws-4", "dave", 4L, "cache-01", null, 80, 24);
        rec.close(TerminalRecording.STATUS_COMPLETED, "admin");

        assertEquals(TerminalRecording.STATUS_FORCE_CLOSED, saved.get().getStatus());
        assertEquals("admin", saved.get().getClosedBy());
    }

    /** 保留期清理：过期的索引行 + 磁盘文件（含孤儿文件所在的老日期目录）一起删。 */
    @Test
    void cleanupRemovesExpiredRowsFilesAndOrphanDirs(@TempDir Path dir) throws Exception {
        AtomicReference<TerminalRecording> saved = new AtomicReference<>();
        AuditRepositories.TerminalRecordingRepo repo = repoWithVersionedRows(saved);
        TerminalRecordingService service =
            new TerminalRecordingService(repo, configOn(), dir.toString(), 1024 * 1024, 30);

        // 老日期目录里的孤儿文件（索引写失败时的产物）与索引行
        Path oldDir = dir.resolve(LocalDate.now().minusDays(40).toString());
        Files.createDirectories(oldDir);
        Files.writeString(oldDir.resolve("orphan.jsonl"), "{\"type\":\"header\"}");
        TerminalRecording expired = new TerminalRecording();
        expired.setId(99L);
        expired.setSessionId("ws-old");
        expired.setStartedAt(Instant.now().minus(java.time.Duration.ofDays(40)));
        expired.setStatus(TerminalRecording.STATUS_COMPLETED);
        expired.setFilePath(oldDir.resolve("ws-old.jsonl").toString()
            .replace(dir.toString(), "").replace("\\", "/").substring(1));
        Files.writeString(dir.resolve(expired.getFilePath()), "{\"type\":\"header\"}");
        when(repo.findByStartedAtBefore(any(Instant.class))).thenReturn(List.of(expired));

        service.cleanupExpired();

        verify(repo).delete(expired);
        assertEquals(false, Files.exists(oldDir), "过期的日期目录应整体删除");
        assertEquals(false, Files.exists(dir.resolve(expired.getFilePath())), "过期录像文件应删除");

        // 今天的新文件不能被误删
        TerminalRecordingService.Recorder rec = service.start(
            "ws-new", "erin", 5L, "web-02", null, 80, 24);
        rec.output("alive\r\n");
        rec.close(TerminalRecording.STATUS_COMPLETED, null);
        assertTrue(Files.exists(dir.resolve(LocalDate.now().toString()).resolve("ws-new.jsonl")));
    }

    /** 上次 kill -9 遗留的 RUNNING 行在启动时收尾，不能永久滞留。 */
    @Test
    void staleRunningRowsAreClosedOnStartup(@TempDir Path dir) {
        AtomicReference<TerminalRecording> saved = new AtomicReference<>();
        AuditRepositories.TerminalRecordingRepo repo = repoWithVersionedRows(saved);
        TerminalRecordingService service =
            new TerminalRecordingService(repo, configOn(), dir.toString(), 1024 * 1024, 30);

        TerminalRecording stale = new TerminalRecording();
        stale.setId(88L);
        stale.setSessionId("ws-stale");
        stale.setStartedAt(Instant.now().minusSeconds(3600));
        stale.setStatus(TerminalRecording.STATUS_RUNNING);
        when(repo.findByStatus(TerminalRecording.STATUS_RUNNING)).thenReturn(List.of(stale));

        service.closeStaleRunningRows();

        assertEquals(TerminalRecording.STATUS_COMPLETED, stale.getStatus());
        assertTrue(stale.getEndedAt() != null);
        verify(repo).save(stale);
    }
}
