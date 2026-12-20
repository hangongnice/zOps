package com.aiops.config;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 团队版「全自动完全放行」模式成员权限申请与审批记录。
 *
 * <p>团队版默认关闭该模式；平台管理员开启全局开关后，成员需提交申请并经平台管理员审批通过，
 * 才可按账号开放使用，且支持限时过期与随时收回。
 */
@Entity
@Table(name = "full_auto_access_request")
public class FullAutoAccessRequest {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String STATUS_REVOKED = "REVOKED";
    public static final String STATUS_CANCELED = "CANCELED";

    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Getter @Setter
    @Column(nullable = false, length = 64)
    private String username;

    @Getter @Setter
    @Column(nullable = false, length = 500)
    private String reason;

    /** 期望授权时长（小时）；null 或 0 表示长期直到管理员收回。 */
    @Getter @Setter
    @Column(name = "requested_hours")
    private Integer requestedHours;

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
    @Column(name = "review_note", length = 500)
    private String reviewNote;

    @Getter @Setter
    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    /** 授权到期时间；null 表示长期有效，直到管理员收回或总开关关闭。 */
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
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    /** 当前时刻该授权是否有效（已批准且未过期）。 */
    public boolean isActiveAt(Instant now) {
        return STATUS_APPROVED.equals(status)
            && (expiresAt == null || expiresAt.isAfter(now));
    }
}
