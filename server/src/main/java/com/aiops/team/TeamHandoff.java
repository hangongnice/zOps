package com.aiops.team;

import jakarta.persistence.*;
import java.time.Instant;

/** 只保存已选证据快照，不开放来源会话。 */
@Entity
@Table(name = "team_handoff")
public class TeamHandoff {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @Column(name = "team_id", nullable = false) private Long teamId;
    @Column(name = "host_id", nullable = false) private Long hostId;
    @Column(name = "host_name", nullable = false, length = 120) private String hostName;
    @Column(name = "sender_id", nullable = false) private Long senderId;
    @Column(name = "sender_name", nullable = false, length = 64) private String senderName;
    @Column(name = "recipient_id", nullable = false) private Long recipientId;
    @Column(name = "recipient_name", nullable = false, length = 64) private String recipientName;
    @Column(name = "session_id", nullable = false) private Long sessionId;
    @Column(name = "report_id", nullable = false) private Long reportId;
    @Lob @Column(name = "root_cause", nullable = false, columnDefinition = "TEXT") private String rootCause;
    @Lob @Column(name = "evidence_json", nullable = false, columnDefinition = "MEDIUMTEXT") private String evidenceJson;
    @Lob @Column(name = "next_step", nullable = false, columnDefinition = "TEXT") private String nextStep;
    @Column(nullable = false, length = 16) private String status = "PENDING";
    @Column(name = "created_at", nullable = false) private Instant createdAt = Instant.now();
    @Column(name = "accepted_at") private Instant acceptedAt;
    @Column(name = "reviewed_at") private Instant reviewedAt;

    public Long getId() { return id; }
    public Long getTeamId() { return teamId; }
    public void setTeamId(Long v) { teamId = v; }
    public Long getHostId() { return hostId; }
    public void setHostId(Long v) { hostId = v; }
    public String getHostName() { return hostName; }
    public void setHostName(String v) { hostName = v; }
    public Long getSenderId() { return senderId; }
    public void setSenderId(Long v) { senderId = v; }
    public String getSenderName() { return senderName; }
    public void setSenderName(String v) { senderName = v; }
    public Long getRecipientId() { return recipientId; }
    public void setRecipientId(Long v) { recipientId = v; }
    public String getRecipientName() { return recipientName; }
    public void setRecipientName(String v) { recipientName = v; }
    public Long getSessionId() { return sessionId; }
    public void setSessionId(Long v) { sessionId = v; }
    public Long getReportId() { return reportId; }
    public void setReportId(Long v) { reportId = v; }
    public String getRootCause() { return rootCause; }
    public void setRootCause(String v) { rootCause = v; }
    public String getEvidenceJson() { return evidenceJson; }
    public void setEvidenceJson(String v) { evidenceJson = v; }
    public String getNextStep() { return nextStep; }
    public void setNextStep(String v) { nextStep = v; }
    void transferTo(com.aiops.user.SysUser replacement) {
        if (replacement == null) { status = "CLOSED"; return; }
        recipientId = replacement.getId();
        recipientName = replacement.getUsername();
        status = "PENDING";
        acceptedAt = null;
    }
    public String getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getAcceptedAt() { return acceptedAt; }
    public Instant getReviewedAt() { return reviewedAt; }
}
