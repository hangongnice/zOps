package com.aiops.team;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 团队高危操作审批（数据库表 team_approval）。
 *
 * <p>一条记录就是「某人想在某台主机上跑某条命令」的完整生命周期：
 * 申请 → 同团队另一名管理员审批 → 通过后由平台真实执行 → 结果与输出留在这里。
 *
 * <p>把 {@code hostName} / {@code applicantName} 冗余存下来是有意的：
 * 主机被删、成员退出之后，审计里仍然要知道「当时是谁、在哪台机器上、做了什么」。
 */
@Entity
@Table(name = "team_approval")
public class TeamApproval {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String STATUS_EXPIRED = "EXPIRED";
    public static final String STATUS_CANCELED = "CANCELED";
    /** 已被审批人原子占用、正在真实执行；此状态不可再被改回其它终态。 */
    public static final String STATUS_EXECUTING = "EXECUTING";
    /** 占用后结果不明（进程中断、连接丢失），仅作展示，不再继续流转。 */
    public static final String STATUS_UNKNOWN = "UNKNOWN";

    public static final String RISK_LOW = "LOW";
    public static final String RISK_MEDIUM = "MEDIUM";
    public static final String RISK_HIGH = "HIGH";

    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(name = "team_id", nullable = false)
    private Long teamId;

    @Getter @Setter
    @Column(name = "applicant_id", nullable = false)
    private Long applicantId;

    @Getter @Setter
    @Column(name = "applicant_name", nullable = false, length = 64)
    private String applicantName;

    @Getter @Setter
    @Column(name = "host_id", nullable = false)
    private Long hostId;

    @Getter @Setter
    @Column(name = "host_name", nullable = false, length = 120)
    private String hostName;

    @Getter @Setter
    @Lob
    @Column(nullable = false, columnDefinition = "TEXT")
    private String command;

    @Getter @Setter
    @Column(nullable = false, length = 500)
    private String reason;

    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String risk = RISK_MEDIUM;

    @Getter @Setter
    @Column(name = "risk_reason", length = 255)
    private String riskReason;

    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String status = STATUS_PENDING;

    @Getter @Setter
    @Column(name = "reviewer_id")
    private Long reviewerId;

    @Getter @Setter
    @Column(name = "reviewer_name", length = 64)
    private String reviewerName;

    @Getter @Setter
    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    @Getter @Setter
    @Column(name = "review_note", length = 500)
    private String reviewNote;

    @Getter @Setter
    @Column(name = "executed_at")
    private Instant executedAt;

    @Getter @Setter
    @Column(name = "exit_code")
    private Integer exitCode;

    @Getter @Setter
    @Lob
    @Column(name = "exec_output", columnDefinition = "MEDIUMTEXT")
    private String execOutput;

    @Getter @Setter
    @Column(name = "exec_error", length = 500)
    private String execError;

    @Getter @Setter
    @Column(name = "expires_at")
    private Instant expiresAt;

    @Getter @Setter
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Getter @Setter
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    /** 是否还停在待审批（过期时间已过的算作已作废）。 */
    public boolean isPendingNow(Instant now) {
        return STATUS_PENDING.equals(status)
            && (expiresAt == null || expiresAt.isAfter(now));
    }
}
