package com.aiops.team.work;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name="team_work_change", uniqueConstraints=@UniqueConstraint(name="uq_work_alert", columnNames="alert_id"))
public class WorkChange {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    @Column(name="team_id", nullable=false) Long teamId;
    @Column(name="host_id", nullable=false) Long hostId;
    @Column(name="host_name", nullable=false, length=128) String hostName;
    @Column(name="alert_id") Long alertId;
    @Column(name="title", nullable=false, length=180) String title;
    @Column(name="owner_id") Long ownerId;
    @Column(name="owner_name", length=64) String ownerName;
    @Column(name="state", nullable=false, length=16) String state;
    @Column(name="revision", nullable=false) Long revision;
    @Column(name="created_at", nullable=false) Instant createdAt;
    @Column(name="updated_at", nullable=false) Instant updatedAt;
}
