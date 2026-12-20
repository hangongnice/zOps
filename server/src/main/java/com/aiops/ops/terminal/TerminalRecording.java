package com.aiops.ops.terminal;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 一次交互终端会话的录像索引（表 terminal_recording）。
 *
 * <p>录像本体是磁盘上的 JSONL 文件（header + 输出事件 + 尺寸事件），
 * 数据库只存元数据：谁、在哪台机、什么时候、多久、多大。
 * 这样列表页可以只查库，点「回放」时再按 id 读文件。
 */
@Entity
@Table(name = "terminal_recording")
public class TerminalRecording {

    /** 正在录制（会话还开着）。 */
    public static final String STATUS_RUNNING = "RUNNING";
    /** 正常关闭。 */
    public static final String STATUS_COMPLETED = "COMPLETED";
    /** 管理员强制断开。 */
    public static final String STATUS_FORCE_CLOSED = "FORCE_CLOSED";
    /** 录像文件或索引无法写入。 */
    public static final String STATUS_FAILED = "FAILED";
    /** 超过单场上限，后面的输出没有录。 */
    public static final String STATUS_TRUNCATED = "TRUNCATED";

    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** WebSocket 会话 id，用来和在线会话对上。 */
    @Getter @Setter
    @Column(name = "session_id", nullable = false, length = 64)
    private String sessionId;

    @Getter @Setter
    @Column(nullable = false, length = 64)
    private String username;

    @Getter @Setter
    @Column(name = "host_id", nullable = false)
    private Long hostId;

    @Getter @Setter
    @Column(name = "host_name", length = 128)
    private String hostName;

    @Getter @Setter
    @Column(name = "client_ip", length = 64)
    private String clientIp;

    @Getter @Setter
    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Getter @Setter
    @Column(name = "ended_at")
    private Instant endedAt;

    @Getter @Setter
    @Column(name = "duration_ms", nullable = false)
    private Long durationMs = 0L;

    @Getter @Setter
    @Column(name = "size_bytes", nullable = false)
    private Long sizeBytes = 0L;

    /** 输出事件条数（不含 header / resize），列表页用来判断有没有内容。 */
    @Getter @Setter
    @Column(name = "event_count", nullable = false)
    private Integer eventCount = 0;

    @Getter @Setter
    @Column(nullable = false)
    private Integer cols = 80;

    /** 列名用 term_rows：MySQL 8 里 rows 是保留字（窗口函数），不加引号会语法错误。 */
    @Getter @Setter
    @Column(name = "term_rows", nullable = false)
    private Integer rows = 24;

    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String status = STATUS_RUNNING;

    /** 强制断开它的管理员；正常关闭为空。 */
    @Getter @Setter
    @Column(name = "closed_by", length = 64)
    private String closedBy;

    /** 相对录像目录的路径，例如 2026-10-23/<sessionId>.jsonl。 */
    @Getter @Setter
    @Column(name = "file_path", nullable = false, length = 255)
    private String filePath;
}
