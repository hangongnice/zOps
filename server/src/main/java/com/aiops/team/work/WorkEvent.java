package com.aiops.team.work;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name="team_work_event", uniqueConstraints={@UniqueConstraint(name="uq_work_ref",columnNames={"kind","ref_id"}), @UniqueConstraint(name="uq_work_audit",columnNames="audit_id")})
public class WorkEvent {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    @Column(name="change_id", nullable=false) Long changeId;
    @Column(name="kind", nullable=false, length=32) String kind;
    @Column(name="actor_id", nullable=false) Long actorId;
    @Column(name="actor_name", nullable=false, length=64) String actorName;
    @Column(name="note", length=1200) String note;
    @Column(name="ref_id") Long refId;
    @Column(name="audit_id") Long auditId;
    @Column(name="created_at", nullable=false) Instant createdAt;
}
