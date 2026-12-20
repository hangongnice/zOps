package com.aiops.team;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * 团队成员实体（企业版）。
 *
 * <p>记录用户与团队的多对多关系，以及在团队中的角色。
 */
@Entity
@Table(name = "team_member")
public class TeamMember {
    @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(name = "team_id", nullable = false)
    private Long teamId;

    @Getter @Setter
    @Column(name = "user_id", nullable = false)
    private Long userId;

    /**
     * 团队角色：ADMIN（管理员）/ OPERATOR（运维）/ READONLY（只读）
     */
    @Getter @Setter
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private TeamRole role = TeamRole.OPERATOR;

    @Getter
    @Column(name = "joined_at", nullable = false, updatable = false)
    private Instant joinedAt;

    /** 邀请人 ID */
    @Getter @Setter
    @Column(name = "invited_by")
    private Long invitedBy;

    @PrePersist
    void onCreate() {
        this.joinedAt = Instant.now();
    }

    // Getters and Setters
    public Long getId() {
        return id;
    }
}
