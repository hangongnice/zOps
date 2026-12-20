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

/** 团队宿主机上的虚拟机归属与已占资源台账（数据库表 team_vm_allocation）。 */
@Entity
@Table(
    name = "team_vm_allocation",
    uniqueConstraints = @UniqueConstraint(name = "uk_team_vm_alloc_host_vm", columnNames = {"host_id", "vm_name"})
)
public class TeamVmAllocation {

    public static final String STATE_ACTIVE = "ACTIVE";
    public static final String STATE_RESERVING = "RESERVING";

    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(name = "team_id", nullable = false)
    private Long teamId;

    @Getter @Setter
    @Column(name = "host_id", nullable = false)
    private Long hostId;

    @Getter @Setter
    @Column(name = "vm_name", nullable = false, length = 64)
    private String vmName;

    @Getter @Setter
    @Column(name = "vm_uuid", length = 64)
    private String vmUuid;

    @Getter @Setter
    @Column(name = "owner_user_id")
    private Long ownerUserId;

    @Getter @Setter
    @Column(name = "owner_username", length = 64)
    private String ownerUsername;

    @Getter @Setter
    @Column(nullable = false)
    private Integer vcpus = 1;

    @Getter @Setter
    @Column(name = "memory_mb", nullable = false)
    private Integer memoryMb = 512;

    @Getter @Setter
    @Column(name = "disk_gb", nullable = false)
    private Integer diskGb = 0;

    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String state = STATE_ACTIVE;

    @Getter @Setter
    @Column(name = "assigned_by", length = 64)
    private String assignedBy;

    @Getter @Setter
    @Column(name = "assigned_at")
    private Instant assignedAt;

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
