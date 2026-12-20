package com.aiops.ops.terminal;

import com.aiops.common.BizException;
import com.aiops.repo.AuditRepositories;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 终端会话录像：把 WebSocket 终端的输出流按行落盘，供管理员回放。
 *
 * <p>格式是 JSONL，一行一个事件：
 * <pre>
 * {"type":"header","version":1,"sessionId":"…","username":"…","hostName":"…",
 *  "startedAt":"…","cols":80,"rows":24}
 * {"t":1234,"o":"output chunk"}      输出（PTY 会回显输入，所以只录输出就能还原屏幕）
 * {"t":5678,"r":[100,30]}            窗口尺寸变化
 * {"t":9999,"x":"recording truncated"} 超过上限，后面不再录
 * </pre>
 *
 * <p>只落盘、不进数据库正文：录像可能有几十 MB，放 MySQL 会拖垮备份。
 * 数据库只存元数据索引，回放时按 id 读文件。
 */
@Service
public class TerminalRecordingService {

    private static final Logger log = LoggerFactory.getLogger(TerminalRecordingService.class);

    /** 单次回放最多返回的事件行数，防止把超大文件一次性塞进浏览器。 */
    static final int MAX_EVENTS = 200_000;

    private final AuditRepositories.TerminalRecordingRepo repo;
    private final com.aiops.config.SystemConfigService config;
    private final ObjectMapper json = new ObjectMapper();
    private final Path baseDir;
    private final long maxBytes;
    private final int retentionDays;
    private com.aiops.security.SecurityService crypto;

    @org.springframework.beans.factory.annotation.Autowired
    public void setCrypto(com.aiops.security.SecurityService crypto) { this.crypto = crypto; }

    public TerminalRecordingService(
        AuditRepositories.TerminalRecordingRepo repo,
        com.aiops.config.SystemConfigService config,
        @Value("${aiops.recording.dir:recordings}") String dir,
        @Value("${aiops.recording.max-bytes:20971520}") long maxBytes,
        @Value("${aiops.recording.retention-days:30}") int retentionDays) {
        this.repo = repo;
        this.config = config;
        this.baseDir = Paths.get(dir).toAbsolutePath().normalize();
        this.maxBytes = maxBytes > 0 ? maxBytes : 20L * 1024 * 1024;
        this.retentionDays = Math.max(retentionDays, 1);
    }

    /**
     * 启动时把上次异常退出遗留的 RUNNING 索引行收尾。
     *
     * <p>{@code @PreDestroy} 只覆盖优雅停机；kill -9 / 断电后 RUNNING 行会永久
     * 滞留。启动此刻不可能有活着的会话，所以见到的 RUNNING 全是遗留。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.config.DistributedLeaseService leases;

    private static String recordingKey(String sessionId) {
        return "recording:" + java.util.UUID.nameUUIDFromBytes(sessionId.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void closeStaleRunningRows() {
        try {
            repo.findByStatus(TerminalRecording.STATUS_RUNNING).forEach(snapshot -> {
                if (leases == null) closeAbandoned(snapshot);
                else if (snapshot.getSessionId() != null)
                    leases.recoverKnownExpired(recordingKey(snapshot.getSessionId()),
                        () -> repo.findById(snapshot.getId()).ifPresent(this::closeAbandoned));
            });
        } catch (RuntimeException e) {
            log.warn("收尾遗留的终端录像索引失败：{}", e.getMessage());
        }
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=60000,initialDelay=60000)
    public void checkAbandoned() {
        if (leases != null) closeStaleRunningRows();
    }

    private void closeAbandoned(TerminalRecording row) {
        if (!TerminalRecording.STATUS_RUNNING.equals(row.getStatus())) return;
        row.setStatus(TerminalRecording.STATUS_COMPLETED);
        if (row.getEndedAt() == null) row.setEndedAt(row.getStartedAt());
        repo.save(row);
    }

    /**
     * 每天清理过期录像（索引行 + 磁盘文件一起删）。
     *
     * <p>录像文件按「日期/会话.jsonl」组织；索引写失败产生的孤儿文件没有对应行，
     * 按目录日期整体过期删除。单文件有 max-bytes 上限，但没有这道清理的话
     * 文件数量无上限，堡垒机场景下迟早写满磁盘。
     */
    @org.springframework.scheduling.annotation.Scheduled(cron = "0 30 4 * * *")
    public void cleanupExpired() {
        Instant cutoff = Instant.now().minus(java.time.Duration.ofDays(retentionDays));
        int deleted = 0;
        try {
            for (TerminalRecording row : repo.findByStartedAtBefore(cutoff)) {
                try {
                    Files.deleteIfExists(resolve(row.getFilePath()));
                } catch (IOException e) {
                    log.warn("删除录像文件失败 {}：{}", row.getFilePath(), e.getMessage());
                }
                repo.delete(row);
                deleted++;
            }
            // 孤儿文件：目录名按日期解析，过期目录整个删掉
            LocalDate cutoffDate = LocalDate.now().minusDays(retentionDays);
            if (Files.isDirectory(baseDir)) {
                try (var days = Files.list(baseDir)) {
                    for (Path dayDir : days.filter(Files::isDirectory).toList()) {
                        LocalDate d;
                        try {
                            d = LocalDate.parse(dayDir.getFileName().toString());
                        } catch (RuntimeException e) {
                            continue; // 不是日期目录，不碰
                        }
                        if (!d.isBefore(cutoffDate)) {
                            continue;
                        }
                        try (var files = Files.list(dayDir)) {
                            for (Path f : files.toList()) {
                                Files.deleteIfExists(f);
                            }
                        }
                        Files.deleteIfExists(dayDir);
                    }
                }
            }
            if (deleted > 0) {
                log.info("已清理 {} 条过期终端录像（保留 {} 天）", deleted, retentionDays);
            }
        } catch (IOException | RuntimeException e) {
            log.warn("清理过期终端录像失败：{}", e.getMessage());
        }
    }

    /** 开始录制；返回的 Recorder 必须由调用方在会话结束时 close()。 */
    public Recorder start(String sessionId, String username, Long hostId, String hostName,
                          String clientIp, int cols, int rows) {
        // 轻堡垒机的会话录像默认关闭（个人使用时没必要占磁盘）。
        if (config != null && !config.fortressRecording()) {
            return disabledRecorder();
        }
        String safeId = sanitize(sessionId);
        String rel = LocalDate.now() + "/" + safeId + ".jsonl";
        Path file = baseDir.resolve(rel).normalize();
        if (!file.startsWith(baseDir)) {
            return disabledRecorder();
        }

        TerminalRecording row = new TerminalRecording();
        row.setSessionId(sessionId);
        row.setUsername(username);
        row.setHostId(hostId);
        row.setHostName(hostName);
        row.setClientIp(clientIp);
        row.setStartedAt(Instant.now());
        row.setCols(Math.max(cols, 1));
        row.setRows(Math.max(rows, 1));
        row.setStatus(TerminalRecording.STATUS_RUNNING);
        row.setFilePath(rel);
        var lease = leases == null ? null : leases.reserveWork(recordingKey(sessionId)).orElse(null);
        if (leases != null && lease == null) return failedRecorder();
        try {
            row = repo.save(row);
        } catch (RuntimeException e) {
            if (lease != null) leases.releaseWork(lease);
            log.warn("终端录像索引写入失败：{}", e.getMessage());
            return failedRecorder();
        }
        if (row.getId() == null) {
            if (lease != null) leases.releaseWork(lease);
            return failedRecorder();
        }

        try {
            Files.createDirectories(file.getParent());
            if (Files.getFileStore(file.getParent()).supportsFileAttributeView("posix")) {
                var directoryPermissions = java.nio.file.attribute.PosixFilePermissions.fromString("rwx------");
                Files.setPosixFilePermissions(baseDir, directoryPermissions);
                Files.setPosixFilePermissions(file.getParent(), directoryPermissions);
                Files.createFile(file, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                    java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")));
            } else {
                Files.createFile(file);
            }
            BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.WRITE);
            Recorder r = new Recorder(row.getId(), writer, System.currentTimeMillis(), cols, rows);
            r.lease = lease;
            Map<String, Object> header = new LinkedHashMap<>();
            header.put("type", "header");
            header.put("version", 1);
            header.put("sessionId", sessionId);
            header.put("username", username);
            header.put("hostId", hostId);
            header.put("hostName", hostName);
            header.put("startedAt", row.getStartedAt().toString());
            header.put("cols", cols);
            header.put("rows", rows);
            r.writeLine(header);
            if (r.failed) r.close(TerminalRecording.STATUS_FAILED, null);
            return r;
        } catch (IOException | RuntimeException e) {
            if (lease != null) leases.releaseWork(lease);
            log.warn("无法创建终端录像文件 {}：{}", file, e.getMessage());
            if (row.getId() != null) {
                row.setStatus(TerminalRecording.STATUS_FAILED);
                row.setEndedAt(Instant.now());
                try {
                    repo.save(row);
                } catch (RuntimeException ignored) {
                    // 索引更新失败不影响主流程
                }
            }
            return failedRecorder();
        }
    }

    /** 读取一段录像的元数据与事件（回放用）。 */
    public Map<String, Object> detail(Long id, int limit) {
        TerminalRecording row = repo.findById(id)
            .orElseThrow(() -> new BizException(404, "找不到这段录像"));
        Path file = resolve(row.getFilePath());
        int max = Math.min(Math.max(limit, 1), MAX_EVENTS);

        List<String> events = new ArrayList<>();
        boolean eventsTruncated = false;
        int dropped = 0;
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (events.size() >= max) {
                    eventsTruncated = true;
                    break;
                }
                if (line.isBlank()) {
                    continue;
                }
                if (line.startsWith("enc1:")) {
                    if (crypto == null) throw new BizException(503, "录像解密服务不可用");
                    try { line = crypto.decrypt(line.substring(5)); }
                    catch (RuntimeException e) { throw new BizException(503, "录像无法解密，请检查凭据密钥与文件完整性"); }
                }
                // 进程崩溃时最后一行可能只写进半截（重启后的新追加会让它落在中间）。
                // 残行交给前端 JSON.parse 必然失败，还会拖死整段回放 —— 读取时丢弃。
                if (isCompleteEventLine(line)) {
                    events.add(line);
                } else {
                    dropped++;
                }
            }
        } catch (IOException e) {
            throw new BizException(404, "录像文件不存在或无法读取");
        }
        if (dropped > 0) {
            log.warn("录像 {} 有 {} 行损坏（进程崩溃时的半行写入），回放已跳过", id, dropped);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        // 只回安全的元数据：实体里的 filePath 是服务端磁盘路径，不能下发给前端
        out.put("recording", publicView(row));
        out.put("events", events);
        out.put("eventsTruncated", eventsTruncated);
        return out;
    }

    /** 录像的对外视图：去掉服务端磁盘路径等内部字段。 */
    public static Map<String, Object> publicView(TerminalRecording r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("sessionId", r.getSessionId());
        m.put("username", r.getUsername());
        m.put("hostId", r.getHostId());
        m.put("hostName", r.getHostName());
        m.put("clientIp", r.getClientIp());
        m.put("startedAt", r.getStartedAt());
        m.put("endedAt", r.getEndedAt());
        m.put("durationMs", r.getDurationMs());
        m.put("sizeBytes", r.getSizeBytes());
        m.put("eventCount", r.getEventCount());
        m.put("cols", r.getCols());
        m.put("rows", r.getRows());
        m.put("status", r.getStatus());
        m.put("closedBy", r.getClosedBy());
        return m;
    }

    /**
     * 把录像导出成明文 JSONL（每行一个事件），逐行解密后流式写出。
     *
     * <p>磁盘上存的是 {@code enc1:} 前缀的密文行，直接下载密文没有意义。
     *
     * <p>两步走：先整段校验（解密 + 判完整），任何一行坏了就整份拒绝 ——
     * 否则用户会拿到一个"看起来下载成功、其实缺了尾巴"的文件；
     * 校验通过后再第二遍流式写出，不把整份录像载入内存。
     */
    public void exportJsonl(Long id, java.io.OutputStream out) {
        TerminalRecording row = repo.findById(id)
            .orElseThrow(() -> new BizException(404, "找不到这段录像"));
        Path file = resolve(row.getFilePath());
        // 第一遍：只校验，不输出
        verifyComplete(file);
        // 第二遍：流式写出
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            java.io.BufferedWriter writer = new java.io.BufferedWriter(
                new java.io.OutputStreamWriter(out, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                if (line.startsWith("enc1:")) {
                    line = crypto.decrypt(line.substring(5));
                }
                writer.write(line);
                writer.newLine();
            }
            writer.flush();
        } catch (IOException e) {
            throw new BizException(404, "录像文件不存在或无法读取");
        }
    }

    /** 逐行解密并校验完整性：任何一行坏了就整份拒绝，不产出半截文件。 */
    private void verifyComplete(Path file) {
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                if (line.startsWith("enc1:")) {
                    if (crypto == null) throw new BizException(503, "录像解密服务不可用");
                    try {
                        line = crypto.decrypt(line.substring(5));
                    } catch (RuntimeException e) {
                        throw new BizException(503, "录像无法解密，请检查凭据密钥与文件完整性");
                    }
                }
                if (!isCompleteEventLine(line)) {
                    throw new BizException(500, "录像文件存在损坏内容，已中止导出；可在回放中查看有效内容");
                }
            }
        } catch (IOException e) {
            throw new BizException(404, "录像文件不存在或无法读取");
        }
    }

    /** 一行是否是完整的事件 JSON 对象（回放的事件行都以 { 开头）。 */
    private boolean isCompleteEventLine(String line) {
        try {
            return json.readValue(line, Object.class) instanceof Map;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 删除录像文件与索引（留给后续的清理任务用）。 */
    public void delete(Long id) {
        repo.findById(id).ifPresent(row -> {
            try {
                Files.deleteIfExists(resolve(row.getFilePath()));
            } catch (IOException e) {
                log.warn("删除录像文件失败 {}：{}", row.getFilePath(), e.getMessage());
            }
            repo.delete(row);
        });
    }

    private Recorder disabledRecorder() {
        return new Recorder(false);
    }

    private Recorder failedRecorder() {
        return new Recorder(true);
    }

    private Path resolve(String rel) {
        Path p = baseDir.resolve(rel).normalize();
        if (!p.startsWith(baseDir)) {
            throw new BizException(400, "非法的录像路径");
        }
        return p;
    }

    private static String sanitize(String s) {
        if (s == null || s.isBlank()) {
            return "unknown";
        }
        return s.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    /** 一次会话的写句柄：线程安全，写满上限后自动停写。 */
    public final class Recorder {
        private final Long id;
        private final BufferedWriter writer;
        private final long startedAtMillis;
        private long bytes;
        private int eventCount;
        private int cols;
        private int rows;
        private boolean truncated;
        private boolean failed;
        private com.aiops.config.DistributedLeaseService.LeaseHandle lease;
        private boolean closed;
        private final boolean enabled;

        private Recorder(Long id, BufferedWriter writer, long startedAtMillis, int cols, int rows) {
            this.id = id;
            this.writer = writer;
            this.startedAtMillis = startedAtMillis;
            this.cols = cols;
            this.rows = rows;
            this.enabled = writer != null;
        }

        private Recorder(boolean failed) {
            this(null, null, System.currentTimeMillis(), 80, 24);
            this.failed = failed;
        }

        public synchronized String state() {
            if (failed) return "failed";
            if (truncated) return "truncated";
            return enabled ? "recording" : "off";
        }

        /** 记录一段终端输出。 */
        public synchronized void output(String data) {
            if (!enabled || failed || closed || data == null || data.isEmpty()) {
                return;
            }
            if (bytes >= maxBytes) {
                markTruncated();
                return;
            }
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("t", System.currentTimeMillis() - startedAtMillis);
            e.put("o", data);
            writeLine(e);
            eventCount++;
        }

        /** 记录窗口尺寸变化，回放时据此还原画面。 */
        public synchronized void resize(int newCols, int newRows) {
            if (!enabled || failed || closed || (newCols == cols && newRows == rows)) {
                return;
            }
            this.cols = newCols;
            this.rows = newRows;
            if (bytes >= maxBytes) {
                markTruncated();
                return;
            }
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("t", System.currentTimeMillis() - startedAtMillis);
            e.put("r", List.of(newCols, newRows));
            writeLine(e);
        }

        /** 结束录制并回写索引。status 用 TerminalRecording.STATUS_*。 */
        public synchronized void close(String status, String closedBy) {
            close(status, closedBy, null);
        }

        public synchronized void close(String status, String closedBy, String reason) {
            if (closed) {
                return;
            }
            if (enabled && !failed && reason != null) {
                Map<String, Object> event = new LinkedHashMap<>();
                event.put("t", System.currentTimeMillis() - startedAtMillis);
                event.put("end", reason);
                writeLine(event);
            }
            closed = true;
            if (enabled) {
                try {
                    writer.flush();
                } catch (IOException e) {
                    failed = true;
                    log.debug("刷新录像文件失败：{}", e.getMessage());
                } finally {
                    try { writer.close(); }
                    catch (IOException e) {
                        failed = true;
                        log.debug("关闭录像文件失败：{}", e.getMessage());
                    }
                }
            }
            if (id == null) {
                return;
            }
            try {
                Runnable publish = () -> repo.findById(id).ifPresent(row -> {
                    if (!TerminalRecording.STATUS_RUNNING.equals(row.getStatus())) return;
                    row.setEndedAt(Instant.now());
                    row.setDurationMs(System.currentTimeMillis() - startedAtMillis);
                    row.setSizeBytes(bytes);
                    row.setEventCount(eventCount);
                    if (failed) {
                        row.setStatus(TerminalRecording.STATUS_FAILED);
                    } else if (closedBy != null) {
                        row.setStatus(TerminalRecording.STATUS_FORCE_CLOSED);
                        row.setClosedBy(closedBy);
                    } else {
                        row.setStatus(truncated
                            ? TerminalRecording.STATUS_TRUNCATED : status);
                    }
                    repo.save(row);
                });
                if (lease == null) publish.run();
                else leases.writeWhileOwned(lease, publish);
            } catch (RuntimeException e) {
                log.warn("更新终端录像索引失败：{}", e.getMessage());
            } finally {
                if (lease != null) leases.releaseWork(lease);
            }
        }

        private void markTruncated() {
            if (truncated) {
                return;
            }
            truncated = true;
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("t", System.currentTimeMillis() - startedAtMillis);
            e.put("x", "recording truncated");
            writeLine(e);
        }

        private void writeLine(Map<String, Object> value) {
            try {
                String line = json.writeValueAsString(value);
                if (crypto != null) line = "enc1:" + crypto.encrypt(line);
                writer.write(line);
                writer.newLine();
                writer.flush();
                bytes += line.getBytes(StandardCharsets.UTF_8).length + 1;
            } catch (IOException | RuntimeException e) {
                failed = true;
                log.debug("写录像失败：{}", e.getMessage());
            }
        }
    }
}
