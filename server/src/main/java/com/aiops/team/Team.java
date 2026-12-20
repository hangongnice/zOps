package com.aiops.team;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * 团队实体（企业版）。
 *
 * <p>团队是企业版多人协作的基础单位，主机、审计等资源按团队组织。
 * 个人版用户升级到企业版时可以创建团队或加入现有团队。
 */
@Entity
@Table(name = "team")
public class Team {
    @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(nullable = false, unique = true, length = 64)
    private String name;

    @Getter @Setter
    @Column(length = 255)
    private String description;

    /** 创建者/所有者 ID */
    @Getter @Setter
    @Column(name = "owner_id", nullable = false)
    private Long ownerId;

    @Getter
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Getter
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** 解散后保留团队及成员快照供历史追溯，不再视为有效成员关系。 */
    @Getter @Setter
    @Column(name = "dissolved_at")
    private Instant dissolvedAt;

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

    // Getters and Setters
    public Long getId() {
        return id;
    }
}
