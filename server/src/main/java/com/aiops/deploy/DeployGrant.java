package com.aiops.deploy;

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

/** 一次部署权限的申请或授权（数据库表 deploy_grant）。 */
@Entity
@Table(name = "deploy_grant")
public class DeployGrant {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String STATUS_EXPIRED = "EXPIRED";
    public static final String STATUS_REVOKED = "REVOKED";

    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String status = STATUS_PENDING;

    @Getter @Setter
    @Column(nullable = false, length = 500)
    private String purpose;

    /** 期望开始时间；null 表示尽快。 */
    @Getter @Setter
    @Column(name = "requested_start")
    private Instant requestedStart;

    /** 期望时长（小时）；null 或 0 表示由管理员决定。 */
    @Getter @Setter
    @Column(name = "requested_hours")
    private Integer requestedHours;

    @Getter @Setter
    @Lob
    @Column(name = "plan_text", columnDefinition = "TEXT")
    private String planText;

    @Getter @Setter
    @Column(name = "requested_at", nullable = false)
    private Instant requestedAt;

    @Getter @Setter
    @Column(name = "reviewed_by", length = 64)
    private String reviewedBy;

    @Getter @Setter
    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    @Getter @Setter
    @Column(name = "review_note", length = 500)
    private String reviewNote;

    /** 到期时间；null 表示永久。 */
    @Getter @Setter
    @Column(name = "expires_at")
    private Instant expiresAt;

    /**
     * 授权范围：ALL = 该用户全部主机；HOSTS = 仅限 host_ids 里列出的主机。
     *
     * <p>只在管理员开启「按资产授权」时生效；关闭时这两列不参与判定，
     * 保持「一次授权覆盖全部」的轻量用法。
     */
    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String scope = "ALL";

    /** scope=HOSTS 时的主机 id 列表，逗号分隔。 */
    @Getter @Setter
    @Lob
    @Column(name = "host_ids", columnDefinition = "TEXT")
    private String hostIds;

    @Getter
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Getter
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
        if (this.requestedAt == null) {
            this.requestedAt = now;
        }
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    /** 当前时刻是否仍然有效（已批准且未过期）。 */
    public boolean isValidAt(Instant now) {
        return STATUS_APPROVED.equals(status)
            && (expiresAt == null || expiresAt.isAfter(now));
    }

    /**
     * 是否覆盖某台主机。scope=ALL 时恒为 true。
     *
     * <p>scope 值只认 ALL / HOSTS 两种：出现其他值（脏数据、大小写漂移）时
     * 按「什么都不覆盖」处理 —— fail-closed，不能让坏值退化成全部放行。
     */
    public boolean covers(Long hostId) {
        if ("ALL".equals(scope)) {
            return true;
        }
        if (!"HOSTS".equals(scope)) {
            return false;
        }
        return hostId != null && hostIdSet().contains(hostId);
    }

    /** 解析 host_ids；格式非法时返回空集合（等于什么主机都不覆盖）。 */
    public java.util.Set<Long> hostIdSet() {
        java.util.Set<Long> out = new java.util.LinkedHashSet<>();
        if (hostIds == null || hostIds.isBlank()) {
            return out;
        }
        for (String part : hostIds.split(",")) {
            try {
                out.add(Long.parseLong(part.trim()));
            } catch (NumberFormatException ignored) {
                // 脏数据跳过
            }
        }
        return out;
    }
}
