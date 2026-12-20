package com.aiops.vm;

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

/** 团队虚拟机额度申请与审批记录（数据库表 team_vm_quota_request）。 */
@Entity
@Table(name = "team_vm_quota_request")
public class TeamVmQuotaRequest {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String STATUS_CANCELED = "CANCELED";
    public static final String STATUS_EXPIRED = "EXPIRED";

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
    @Column(name = "current_vms", nullable = false)
    private Integer currentVms = 0;

    @Getter @Setter
    @Column(name = "current_vcpus", nullable = false)
    private Integer currentVcpus = 0;

    @Getter @Setter
    @Column(name = "current_memory_mb", nullable = false)
    private Integer currentMemoryMb = 0;

    @Getter @Setter
    @Column(name = "current_disk_gb", nullable = false)
    private Integer currentDiskGb = 0;

    @Getter @Setter
    @Column(name = "requested_vms", nullable = false)
    private Integer requestedVms;

    @Getter @Setter
    @Column(name = "requested_vcpus", nullable = false)
    private Integer requestedVcpus;

    @Getter @Setter
    @Column(name = "requested_memory_mb", nullable = false)
    private Integer requestedMemoryMb;

    @Getter @Setter
    @Column(name = "requested_disk_gb", nullable = false)
    private Integer requestedDiskGb;

    @Getter @Setter
    @Column(nullable = false, length = 500)
    private String reason;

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
        if (createdAt == null) createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }
}
