package com.aiops.inspect;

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
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

/** 一条 AI 巡检策略（表 inspection_policy）。 */
@Entity
@Table(name = "inspection_policy", uniqueConstraints = @UniqueConstraint(
    name = "uk_inspection_policy_owner_request", columnNames = {"created_by", "creation_key"}))
public class InspectionPolicy {

    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(nullable = false, length = 120)
    private String name;

    @Getter @Setter
    @Lob
    @Column(name = "host_ids", nullable = false, columnDefinition = "TEXT")
    private String hostIds;

    @Getter @Setter
    @Lob
    @Column(nullable = false, columnDefinition = "TEXT")
    private String focus;

    @Getter @Setter
    @Column(name = "cron_expr", nullable = false, length = 64)
    private String cronExpr;

    @Getter @Setter
    @Column(nullable = false)
    private Integer enabled = 1;

    /** 异常时是否额外发送邮件；站内通知不受此开关影响。 */
    @Getter @Setter
    @Column(name = "mail_notify", nullable = false)
    private Integer mailNotify = 1;

    @Getter @Setter
    @Column(name = "created_by", nullable = false, length = 64)
    private String createdBy;

    /** 创建请求幂等键和原始请求摘要；旧策略为空，不影响已有数据。 */
    @Getter @Setter
    @Column(name = "creation_key", length = 36, updatable = false)
    private String creationKey;

    @Getter @Setter
    @Column(name = "creation_fingerprint", length = 64, updatable = false)
    private String creationFingerprint;

    @Getter @Setter
    @Column(name = "last_run_at")
    private Instant lastRunAt;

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
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
    public Instant getNextPlannedAt() {
        return Integer.valueOf(1).equals(enabled)
            ? com.aiops.common.CronSupport.nextOccurrence(cronExpr, java.time.ZonedDateTime.now()) : null;
    }
}
