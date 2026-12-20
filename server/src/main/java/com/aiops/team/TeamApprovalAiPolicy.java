package com.aiops.team;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 团队审批中心 AI 自动审批与放行规定（数据库表 team_approval_ai_policy）。
 *
 * <p>每个团队最多一条策略记录：由团队组长 / 管理员配置自动化定时巡检频率、
 * 自然语言放行规定、白名单 / 强制暂停规则、风险上限与通知反馈偏好。
 */
@Entity
@Table(name = "team_approval_ai_policy")
public class TeamApprovalAiPolicy {

    /** 判定引擎：AI 结合组长放行规定智能审批（默认）。 */
    public static final String EVAL_AI_WITH_POLICY = "AI_WITH_POLICY";
    /** 判定引擎：严格按组长设置的白名单命令规则自动放行，未命中一律暂停反馈组长。 */
    public static final String EVAL_RULE_ONLY = "RULE_ONLY";

    /** 执行方式：符合规定自动放行执行，发现问题停下来反馈组长（默认）。 */
    public static final String ACTION_AUTO_APPROVE_AND_ESCALATE = "AUTO_APPROVE_AND_ESCALATE";
    /** 执行方式：仅 AI 定时预审并给出建议，全部留待组长人工确认。 */
    public static final String ACTION_ADVISORY_ONLY = "ADVISORY_ONLY";

    public static final String DEFAULT_CRON = "0 */5 * * * *";
    public static final String DEFAULT_ACTIVE_HOURS = "0-24";

    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(name = "team_id", nullable = false, unique = true)
    private Long teamId;

    @Getter @Setter
    @Column(nullable = false)
    private Boolean enabled = false;

    @Getter @Setter
    @Column(name = "evaluation_mode", nullable = false, length = 32)
    private String evaluationMode = EVAL_AI_WITH_POLICY;

    @Getter @Setter
    @Column(name = "action_mode", nullable = false, length = 32)
    private String actionMode = ACTION_AUTO_APPROVE_AND_ESCALATE;

    @Getter @Setter
    @Column(name = "schedule_cron", nullable = false, length = 64)
    private String scheduleCron = DEFAULT_CRON;

    @Getter @Setter
    @Column(name = "active_hours", nullable = false, length = 16)
    private String activeHours = DEFAULT_ACTIVE_HOURS;

    @Getter @Setter
    @Column(name = "max_auto_risk", nullable = false, length = 16)
    private String maxAutoRisk = TeamApproval.RISK_MEDIUM;

    @Getter @Setter
    @Lob
    @Column(name = "policy_prompt", columnDefinition = "TEXT")
    private String policyPrompt;

    @Getter @Setter
    @Lob
    @Column(name = "allow_patterns", columnDefinition = "TEXT")
    private String allowPatterns;

    @Getter @Setter
    @Lob
    @Column(name = "block_patterns", columnDefinition = "TEXT")
    private String blockPatterns;

    @Getter @Setter
    @Column(name = "allowed_host_ids", length = 1000)
    private String allowedHostIds;

    @Getter @Setter
    @Column(name = "auto_approve_vm_quota", nullable = false)
    private Boolean autoApproveVmQuota = false;

    @Getter @Setter
    @Lob
    @Column(name = "vm_quota_rules", columnDefinition = "TEXT")
    private String vmQuotaRules;

    @Getter @Setter
    @Column(name = "notify_on_auto_approve", nullable = false)
    private Boolean notifyOnAutoApprove = true;

    @Getter @Setter
    @Column(name = "notify_on_escalate", nullable = false)
    private Boolean notifyOnEscalate = true;

    @Getter @Setter
    @Column(name = "delegate_admin_id")
    private Long delegateAdminId;

    @Getter @Setter
    @Column(name = "delegate_admin_name", length = 64)
    private String delegateAdminName;

    @Getter @Setter
    @Column(name = "last_run_at", updatable = false)
    private Instant lastRunAt;

    @Getter @Setter
    @Column(name = "last_run_summary", updatable = false, length = 500)
    private String lastRunSummary;

    @Getter @Setter
    @Column(name = "total_auto_approved", updatable = false, nullable = false)
    private Integer totalAutoApproved = 0;

    @Getter @Setter
    @Column(name = "total_escalated", updatable = false, nullable = false)
    private Integer totalEscalated = 0;

    @Getter @Setter
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Getter @Setter
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Getter
    @Column(name = "policy_revision", nullable = false)
    private long revision = 1;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (createdAt == null) createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        revision++;
        updatedAt = Instant.now();
    }

    public boolean isEnabled() { return Boolean.TRUE.equals(enabled); }

    public boolean isAutoApproveVmQuota() { return Boolean.TRUE.equals(autoApproveVmQuota); }

    public boolean isNotifyOnAutoApprove() { return Boolean.TRUE.equals(notifyOnAutoApprove); }

    public boolean isNotifyOnEscalate() { return Boolean.TRUE.equals(notifyOnEscalate); }
}
