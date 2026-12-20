package com.aiops.team;

import jakarta.persistence.*;
import java.time.Instant;

/** 一次离组处置保留一条原始责任记录，包括改派前的接手时间。 */
@Entity
@Table(name = "team_handoff_change")
public class TeamHandoffChange {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
    @Column(name = "handoff_id", nullable = false) public Long handoffId;
    @Column(name = "old_recipient_id", nullable = false) public Long oldRecipientId;
    @Column(name = "old_recipient_name", nullable = false) public String oldRecipientName;
    @Column(name = "old_status", nullable = false) public String oldStatus;
    @Column(name = "old_accepted_at") public Instant oldAcceptedAt;
    @Column(name = "new_recipient_id") public Long newRecipientId;
    @Column(name = "new_recipient_name") public String newRecipientName;
    @Column(name = "operator_id") public Long operatorId;
    @Column(name = "changed_at", nullable = false) public Instant changedAt;
}
