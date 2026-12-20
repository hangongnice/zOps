package com.aiops.collaboration;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * 资源锁实体（企业版协作）。
 *
 * <p>用于标记资源被占用状态，避免多人同时操作同一资源产生冲突。
 * 这是软锁（只做提示，不强制阻止），锁会自动过期释放。
 */
@Entity
@Table(name = "resource_lock")
public class ResourceLock {
    @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Enumerated(EnumType.STRING)
    @Column(name = "resource_type", nullable = false, length = 16)
    private ResourceType resourceType;

    @Getter @Setter
    @Column(name = "resource_id", nullable = false)
    private Long resourceId;

    @Getter @Setter
    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Getter @Setter
    @Column(nullable = false, length = 50)
    private String username;

    @Getter @Setter
    @Column(length = 50)
    private String action;

    @Getter
    @Column(name = "locked_at", nullable = false, updatable = false)
    private Instant lockedAt;

    @Getter @Setter
    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @PrePersist
    void onCreate() {
        this.lockedAt = Instant.now();
    }

    // Getters and Setters
    public Long getId() {
        return id;
    }

    /** 判断锁是否已过期 */
    public boolean isExpired() {
        return Instant.now().isAfter(expiresAt);
    }
}
