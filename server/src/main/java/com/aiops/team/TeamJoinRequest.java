package com.aiops.team;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "team_join_request")
public class TeamJoinRequest {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id;
    @Column(name = "team_id", nullable = false) Long teamId;
    @Column(name = "user_id", nullable = false) Long userId;
    @Column(nullable = false, length = 16) String status = "PENDING";
    @Column(name = "created_at", nullable = false) Instant createdAt = Instant.now();
    @Column(name = "reviewed_by") Long reviewedBy;
    @Column(name = "reviewed_at") Instant reviewedAt;
}
