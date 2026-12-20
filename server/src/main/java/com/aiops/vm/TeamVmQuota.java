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
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

/** 团队成员的虚拟机跨宿主机配额上限（数据库表 team_vm_quota）。 */
@Entity
@Table(
    name = "team_vm_quota",
    uniqueConstraints = @UniqueConstraint(name = "uk_team_vm_quota_member", columnNames = {"team_id", "user_id"})
)
public class TeamVmQuota {

    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(name = "team_id", nullable = false)
    private Long teamId;

    @Getter @Setter
    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Getter @Setter
    @Column(name = "max_vms", nullable = false)
    private Integer maxVms = 0;

    @Getter @Setter
    @Column(name = "max_vcpus", nullable = false)
    private Integer maxVcpus = 0;

    @Getter @Setter
    @Column(name = "max_memory_mb", nullable = false)
    private Integer maxMemoryMb = 0;

    @Getter @Setter
    @Column(name = "max_disk_gb", nullable = false)
    private Integer maxDiskGb = 0;

    @Getter @Setter
    @Column(name = "updated_by", length = 64)
    private String updatedBy;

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
