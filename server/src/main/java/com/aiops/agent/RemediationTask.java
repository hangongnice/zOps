package com.aiops.agent;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "remediation_task", uniqueConstraints = @UniqueConstraint(
    name = "uk_remediation_report", columnNames = "report_id"))
public class RemediationTask {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @Column(name = "session_id", nullable = false) private Long sessionId;
    @Column(name = "report_id", nullable = false) private Long reportId;
    @Column(name = "host_id", nullable = false) private Long hostId;
    @Column(name = "owner_id", nullable = false) private Long ownerId;
    @Column(nullable = false, length = 32) private String stage;
    @Lob @Column(name = "fix_result", columnDefinition = "MEDIUMTEXT") private String fixResult;
    @Lob @Column(name = "verify_result", columnDefinition = "MEDIUMTEXT") private String verifyResult;
    @Lob @Column(columnDefinition = "TEXT") private String message;
    @Column(name = "created_at", nullable = false) private Instant createdAt = Instant.now();
    @Column(name = "finished_at") private Instant finishedAt;
    public Long getId() { return id; }
    public Long getSessionId() { return sessionId; }
    public void setSessionId(Long v) { sessionId = v; }
    public Long getReportId() { return reportId; }
    public void setReportId(Long v) { reportId = v; }
    public Long getHostId() { return hostId; }
    public void setHostId(Long v) { hostId = v; }
    public Long getOwnerId() { return ownerId; }
    public void setOwnerId(Long v) { ownerId = v; }
    public String getStage() { return stage; }
    public void setStage(String v) { stage = v; }
    public String getFixResult() { return fixResult; }
    public void setFixResult(String v) { fixResult = v; }
    public String getVerifyResult() { return verifyResult; }
    public void setVerifyResult(String v) { verifyResult = v; }
    public String getMessage() { return message; }
    public void setMessage(String v) { message = v; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getFinishedAt() { return finishedAt; }
    public void setFinishedAt(Instant v) { finishedAt = v; }
}

