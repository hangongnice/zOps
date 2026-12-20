package com.aiops.agent;

import jakarta.persistence.*;
import java.time.Instant;

/** 诊断现场的关键事件；保留工具结果和专家意见供历史回放。 */
@Entity
@Table(name = "agent_session_event", indexes = @Index(name = "idx_session_event", columnList = "session_id,id"))
public class SessionEvent {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "session_id", nullable = false) private Long sessionId;
    @Column(name = "event_type", nullable = false, length = 32) private String eventType;
    @Lob @Column(nullable = false, columnDefinition = "MEDIUMTEXT") private String payload;
    @Column(name = "created_at", nullable = false) private Instant createdAt = Instant.now();
    public Long getId() { return id; }
    public Long getSessionId() { return sessionId; }
    public void setSessionId(Long v) { sessionId = v; }
    public String getEventType() { return eventType; }
    public void setEventType(String v) { eventType = v; }
    public String getPayload() { return payload; }
    public void setPayload(String v) { payload = v; }
    public Instant getCreatedAt() { return createdAt; }
}

