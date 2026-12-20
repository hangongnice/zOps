package com.aiops.team;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 团队审批中心 AI 审阅、自动放行与暂停反馈记录（数据库表 team_approval_ai_review）。
 */
@Entity
@Table(name = "team_approval_ai_review")
public class TeamApprovalAiReview {

    public static final String TARGET_COMMAND = "COMMAND";
    public static final String TARGET_VM_QUOTA = "VM_QUOTA";

    public static final String TRIGGER_MANUAL_EVAL = "MANUAL_EVAL";
    public static final String TRIGGER_MANUAL_AUTO_APPROVE = "MANUAL_AUTO_APPROVE";
    public static final String TRIGGER_SCHEDULED = "SCHEDULED";
    public static final String TRIGGER_BATCH_RUN = "BATCH_RUN";

    public static final String DECISION_APPROVE = "APPROVE";
    public static final String DECISION_ESCALATE = "ESCALATE";
    public static final String DECISION_REJECT = "REJECT";

    public static final String ACTION_AUTO_APPROVED = "AUTO_APPROVED";
    public static final String ACTION_ESCALATED_TO_LEADER = "ESCALATED_TO_LEADER";
    public static final String ACTION_ADVISORY_ONLY = "ADVISORY_ONLY";
    public static final String ACTION_FAILED = "FAILED";

    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(name = "team_id", nullable = false)
    private Long teamId;

    @Getter @Setter
    @Column(name = "target_type", nullable = false, length = 16)
    private String targetType = TARGET_COMMAND;

    @Getter @Setter
    @Column(name = "target_id", nullable = false)
    private Long targetId;

    @Getter @Setter
    @Column(name = "trigger_mode", nullable = false, length = 32)
    private String triggerMode = TRIGGER_MANUAL_EVAL;

    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String decision;

    @Getter @Setter
    @Column(name = "action_taken", nullable = false, length = 32)
    private String actionTaken;

    @Getter @Setter
    @Column(name = "ai_risk", nullable = false, length = 16)
    private String aiRisk = TeamApproval.RISK_MEDIUM;

    @Getter @Setter
    @Column(name = "matched_rule", length = 255)
    private String matchedRule;

    @Getter @Setter
    @Column(nullable = false, length = 1000)
    private String reason;

    @Getter @Setter
    @Column(length = 500)
    private String suggestion;

    @Getter
    @Column(name = "policy_revision")
    private Long policyRevision;
    public void setPolicyRevision(Long value) { policyRevision = value; }

    @Getter @Setter
    @Column(name = "policy_version_at")
    private Instant policyVersionAt;

    @Getter @Setter
    @Column(name = "operator_id")
    private Long operatorId;

    @Getter @Setter
    @Column(name = "operator_name", length = 64)
    private String operatorName;

    @Getter @Setter
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }
}
