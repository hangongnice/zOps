package com.aiops.team;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 团队邀请实体（企业版）。
 *
 * <p>邀请不再直接写入成员表，必须由被邀请人接受后才成为成员。
 */
@Entity
@Table(name = "team_invitation")
public class TeamInvitation {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_ACCEPTED = "ACCEPTED";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String STATUS_CANCELED = "CANCELED";

    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(name = "team_id", nullable = false)
    private Long teamId;

    @Getter @Setter
    @Column(name = "inviter_id", nullable = false)
    private Long inviterId;

    @Getter @Setter
    @Column(name = "invitee_id", nullable = false)
    private Long inviteeId;

    @Getter @Setter
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private TeamRole role = TeamRole.OPERATOR;

    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String status = STATUS_PENDING;

    @Getter
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Getter @Setter
    @Column(name = "responded_at")
    private Instant respondedAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    public boolean isPending() {
        return STATUS_PENDING.equals(status);
    }
}
