package com.aiops.agent;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/** 会话中的一条原始消息；顺序由会话行锁保护。 */
@Entity
@Table(name = "agent_message", uniqueConstraints = @UniqueConstraint(name = "uq_agent_message_session_seq", columnNames = {"session_id", "seq"}))
public class AgentMessage {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "session_id", nullable = false)
    private Long sessionId;
    @Column(nullable = false)
    private long seq;
    @Column(nullable = false, length = 32)
    private String role;
    @Lob @Column(name = "message_json", nullable = false, columnDefinition = "MEDIUMTEXT")
    private String messageJson;

    public AgentMessage() {}
    public AgentMessage(Long sessionId, long seq, String role, String messageJson) {
        this.sessionId = sessionId; this.seq = seq; this.role = role; this.messageJson = messageJson;
    }
    public long getSeq() { return seq; }
    public String getMessageJson() { return messageJson; }
}
