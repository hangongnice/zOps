package com.aiops.memory;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "memory_event", uniqueConstraints = @UniqueConstraint(columnNames = "event_key"))
public class MemoryEvent {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
    @Column(name = "memory_id", nullable = false) public Long memoryId;
    @Column(name = "user_id", nullable = false) public Long userId;
    @Column(name = "team_id") public Long teamId;
    @Column(name = "session_id") public Long sessionId;
    @Column(nullable = false) public Integer revision;
    @Column(nullable = false, length = 24) public String action;
    @Column(nullable = false, length = 1000) public String note;
    @Lob @Column(nullable = false, columnDefinition = "TEXT") public String snapshot;
    @Column(name = "event_key", nullable = false, length = 64) public String eventKey;
    @Column(name = "created_at", nullable = false) public Instant createdAt = Instant.now();
}
