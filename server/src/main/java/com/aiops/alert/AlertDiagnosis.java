package com.aiops.alert;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

@Entity
@Table(name = "alert_diagnosis", uniqueConstraints = @UniqueConstraint(
    name = "uq_alert_diagnosis_user", columnNames = {"user_id", "alert_id"}))
public class AlertDiagnosis {
    public enum Status { RUNNING, COMPLETED, INCONCLUSIVE, FAILED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(nullable = false)
    private Long alertId;
    @Column(nullable = false)
    private Long userId;
    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status;
    private Long sessionId;
    @Column(length = 1000)
    private String summary;

    protected AlertDiagnosis() {}

    AlertDiagnosis(Long alertId, Long userId) {
        this.alertId = alertId;
        this.userId = userId;
    }

    public Long alertId() { return alertId; }
    Long id() { return id; }
    public Status status() { return status; }
    public View view() { return new View(status, sessionId, summary); }

    void update(Status status, Long sessionId, String summary) {
        this.status = status;
        this.sessionId = sessionId;
        this.summary = summary;
    }

    public record View(Status status, Long sessionId, String summary) {}
}
