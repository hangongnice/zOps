-- ============================================================
-- 112: 团队审批中心 AI 联动策略与审阅记录表
--
-- 支持：
--   1. team_approval_ai_policy：按团队配置自动化定时审批机制、组长与管理员放行规定、
--      白名单/强制暂停规则、风险上限、生效时段、限定主机与通知偏好。
--   2. team_approval_ai_review：记录每次 AI 审批评估、自动放行或发现问题暂停反馈组长
--      的完整结论与处置建议，供审批卡片展示与审计追溯。
--
-- 幂等：表已存在则跳过
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS team_approval_ai_policy (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    team_id BIGINT NOT NULL COMMENT '所属团队 ID',
    enabled TINYINT NOT NULL DEFAULT 0 COMMENT '是否启用自动化定时 AI 审批',
    evaluation_mode VARCHAR(32) NOT NULL DEFAULT 'AI_WITH_POLICY' COMMENT 'AI_WITH_POLICY / RULE_ONLY',
    action_mode VARCHAR(32) NOT NULL DEFAULT 'AUTO_APPROVE_AND_ESCALATE' COMMENT 'AUTO_APPROVE_AND_ESCALATE / ADVISORY_ONLY',
    schedule_cron VARCHAR(64) NOT NULL DEFAULT '0 */5 * * * *' COMMENT '定时巡检审批 Cron 表达式',
    active_hours VARCHAR(16) NOT NULL DEFAULT '0-24' COMMENT '自动放行生效时段（如 0-24、9-18、22-6）',
    max_auto_risk VARCHAR(16) NOT NULL DEFAULT 'MEDIUM' COMMENT '允许自动放行的最高护栏风险等级：LOW / MEDIUM / HIGH',
    policy_prompt TEXT NULL COMMENT '组长与管理员的自然语言放行规定',
    allow_patterns TEXT NULL COMMENT '自动放行命令规则（每行一条）',
    block_patterns TEXT NULL COMMENT '强制暂停反馈组长的命令规则（每行一条）',
    allowed_host_ids VARCHAR(1000) NULL COMMENT '限定自动放行的主机 ID 列表（逗号分隔，空=全部团队主机）',
    auto_approve_vm_quota TINYINT NOT NULL DEFAULT 0 COMMENT '是否启用虚拟机额度申请 AI 自动审批',
    vm_quota_rules TEXT NULL COMMENT '虚拟机额度自动放行规定',
    notify_on_auto_approve TINYINT NOT NULL DEFAULT 1 COMMENT 'AI 自动放行执行后是否通知组长',
    notify_on_escalate TINYINT NOT NULL DEFAULT 1 COMMENT '发现问题暂停时是否立即通知组长反馈',
    delegate_admin_id BIGINT NULL COMMENT '授权配置该策略的团队管理员用户 ID',
    delegate_admin_name VARCHAR(64) NULL COMMENT '授权团队管理员账号',
    last_run_at DATETIME NULL COMMENT '上次定时/批量扫描时间',
    last_run_summary VARCHAR(500) NULL COMMENT '上次运行摘要',
    total_auto_approved INT NOT NULL DEFAULT 0 COMMENT '累计 AI 自动放行次数',
    total_escalated INT NOT NULL DEFAULT 0 COMMENT '累计暂停反馈组长次数',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_approval_ai_policy_team (team_id),
    KEY idx_approval_ai_policy_enabled (enabled, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='团队审批中心 AI 自动审批与放行规定';

CREATE TABLE IF NOT EXISTS team_approval_ai_review (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    team_id BIGINT NOT NULL COMMENT '所属团队 ID',
    target_type VARCHAR(16) NOT NULL DEFAULT 'COMMAND' COMMENT 'COMMAND / VM_QUOTA',
    target_id BIGINT NOT NULL COMMENT 'team_approval.id 或 team_vm_quota_request.id',
    trigger_mode VARCHAR(32) NOT NULL DEFAULT 'MANUAL_EVAL' COMMENT 'MANUAL_EVAL / MANUAL_AUTO_APPROVE / SCHEDULED / BATCH_RUN',
    decision VARCHAR(16) NOT NULL COMMENT 'APPROVE / ESCALATE / REJECT',
    action_taken VARCHAR(32) NOT NULL COMMENT 'AUTO_APPROVED / ESCALATED_TO_LEADER / ADVISORY_ONLY / FAILED',
    ai_risk VARCHAR(16) NOT NULL DEFAULT 'MEDIUM' COMMENT 'LOW / MEDIUM / HIGH / UNKNOWN',
    matched_rule VARCHAR(255) NULL COMMENT '命中的放行或拦截规定',
    reason VARCHAR(1000) NOT NULL COMMENT 'AI 评估依据或暂停反馈原因',
    suggestion VARCHAR(500) NULL COMMENT '给组长的处置建议或回滚提醒',
    policy_version_at DATETIME NULL COMMENT '评估时使用的策略更新时间',
    operator_id BIGINT NULL COMMENT '触发或代理审批的组长 ID',
    operator_name VARCHAR(64) NULL COMMENT '触发或代理审批的组长账号',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_approval_ai_review_team (team_id, created_at),
    KEY idx_approval_ai_review_target (target_type, target_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='团队审批中心 AI 审阅与反馈记录';
