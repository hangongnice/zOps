package com.aiops.audit;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.time.Instant;
/** 一条命令执行记录（数据库表 command_audit）。 */
@Entity
@Table(name = "command_audit")
public class CommandAudit {
    public static final String SOURCE_MANUAL = "MANUAL";
    public static final String SOURCE_AGENT = "AGENT";
    /** 定时任务：无人值守自动执行，同样必须留痕。 */
    public static final String SOURCE_SCHEDULE = "SCHEDULE";
    /** AI 巡检：无人值守时段由平台自动发起的排查，必须与人工诊断区分。 */
    public static final String SOURCE_INSPECT = "INSPECT";
    /** 消息网关（微信/飞书/QQ）远程触发的 AI 排查或操作。 */
    public static final String SOURCE_GATEWAY = "GATEWAY";
    /** 账号/设置/权限变更等系统操作留痕。 */
    public static final String SOURCE_SYSTEM = "SYSTEM";
    /** 用户触发的数据库只读查询；只记类别与耗时，不记 SQL 原文或结果。 */
    public static final String SOURCE_DATABASE = "DATABASE";
    /** 用户触发的容器只读查看。 */
    public static final String SOURCE_CONTAINER = "CONTAINER";
    /** 脚本库：用户手动执行脚本库里的脚本。 */
    public static final String SOURCE_SCRIPT = "SCRIPT";
    /** 用户触发的主机只读信息（进程/磁盘/防火墙/SSH 配置）。 */
    public static final String SOURCE_HOSTINFO = "HOSTINFO";
    public static final String SOURCE_VM = "VM";
    public static final String SOURCE_TOOLBOX = "TOOLBOX";
    public static final String REASON_OPERATOR_REJECTED_PREFIX = "操作者拒绝执行：";

    /**
     * 「审批前占位」的两类原因：护栏不允许自动执行 / 危险操作需确认。
     *
     * <p>它们记的是「已经向用户发起审批」，随后还会走人工审批，
     * <b>不是最终拒绝</b>。统计口径必须把这两类从「拦截」里排除，
     * 否则「拦截数」会把「正在等审批」也算进去。
     *
     * <p>抽成常量是因为原先两边各自写一份中文字面量（ExecCommandTool 写、
     * AuditRepo 用 LIKE 匹配），改一个字就静默对不上。
     */
    public static final String REASON_NEEDS_APPROVAL_PREFIX = "护栏不允许自动执行";
    public static final String REASON_DANGEROUS_PREFIX = "危险操作，任何模式下都需确认";
    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Getter @Setter
    @Column(name = "host_id")
    private Long hostId;
    /** 操作开始时取得的团队归属；旧记录为空，不从主机现状补推。 */
    @Getter @Setter
    @Column(name = "team_id")
    private Long teamId;
    /** 新链记录使用版本 2，将团队快照纳入校验；旧记录保持 NULL。 */
    @Getter @Setter
    @Column(name = "hash_version")
    private Integer hashVersion;
    @Getter @Setter
    @Column(nullable = false, length = 64)
    private String operator;
    @Getter @Setter
    @Lob
    @Column(nullable = false, columnDefinition = "TEXT")
    private String command;
    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String source;
    @Getter @Setter
    @Column(nullable = false)
    private Integer allowed = 1;
    @Getter @Setter
    @Column(name = "reject_reason", length = 255)
    private String rejectReason;
    @Getter @Setter
    @Column(name = "exit_code")
    private Integer exitCode;
    @Getter @Setter
    @Lob
    @Column(columnDefinition = "MEDIUMTEXT")
    private String stdout;
    @Getter @Setter
    @Lob
    @Column(columnDefinition = "MEDIUMTEXT")
    private String stderr;
    @Getter @Setter
    @Column(name = "duration_ms")
    private Integer durationMs;
    @Getter @Setter
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** 哈希链：上一条的 entry_hash；链首为空。只在开启「审计防篡改」后写入。 */
    @Getter @Setter
    @Column(name = "prev_hash", length = 64)
    private String prevHash;

    /** 本条记录的 SHA-256（覆盖除 id 外的关键字段）。 */
    @Getter @Setter
    @Column(name = "entry_hash", length = 64)
    private String entryHash;

    @PrePersist
    void onCreate() {
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
    }
}
