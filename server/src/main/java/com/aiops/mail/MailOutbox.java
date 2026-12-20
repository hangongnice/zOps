package com.aiops.mail;

import jakarta.persistence.*;
import java.time.Instant;

/** 持久化通知邮件；不保存 SMTP 凭据，正文和标题加密。 */
@Entity
@Table(name = "mail_outbox")
public class MailOutbox {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id;
    @Column(name="user_id", nullable=false) Long userId;
    @Column(name="event_type", length=16) String eventType;
    @Column(name="source_type", length=16) String sourceType;
    @Column(name="source_id") Long sourceId;
    @Column(name="source_host_id") Long sourceHostId;
    @Column(name="source_team_id") Long sourceTeamId;
    @Column(name="source_host_owner", length=64) String sourceHostOwner;
    @Column(name="cancel_reason", length=128) String cancelReason;
    @Column(name="subject_enc", columnDefinition="TEXT", nullable=false) String subjectEnc;
    @Column(name="body_enc", columnDefinition="MEDIUMTEXT", nullable=false) String bodyEnc;
    @Column(nullable=false, length=16) String status = "PENDING";
    @Column(nullable=false) int attempts;
    @Column(name="next_attempt_at", nullable=false) Instant nextAttemptAt = Instant.now();
    @Column(name="created_at", nullable=false) Instant createdAt = Instant.now();
    @Column(name="finished_at") Instant finishedAt;
}
