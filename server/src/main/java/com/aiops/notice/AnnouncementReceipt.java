package com.aiops.notice;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name="team_announcement_recipient")
@IdClass(AnnouncementReceipt.Key.class)
class AnnouncementReceipt {
    record Key(Long postId, Long userId) implements java.io.Serializable {}
    @Id @Column(name="post_id") Long postId;
    @Id @Column(name="user_id") Long userId;
    @Column(name="member_id") Long memberId;
    Instant openedAt;
    Instant confirmedAt;
}

@Entity
@Table(name="team_announcement")
class TeamAnnouncement {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    Long teamId;
    Long authorId;
    String requestId;
    String fingerprint;
    String title;
    @Column(columnDefinition="TEXT") String content;
    boolean requiredAck;
    Instant createdAt;
    Instant revokedAt;
    Long revokedBy;
}
