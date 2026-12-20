-- ============================================================
-- 074: 团队操作审批表（企业版 · 高危操作双人审批）
--
-- 背景：审批中心此前是前端内存假数据 —— 点「批准」只改本地状态，
-- 命令不会真的执行，也不进审计。这张表把「申请 → 审批 → 执行 → 审计」
-- 落成真实链路。
--
-- 一个请求的完整生命周期：
--   PENDING  申请人提交，等待同团队的另一名管理员处理
--   APPROVED 审批通过，已在本机执行（executed_at / exit_code / 输出都在本表）
--   REJECTED 审批拒绝，不执行
--   EXPIRED  超过 expires_at 仍未审批，自动作废（不再执行）
--   CANCELED 申请人自己撤回
--
-- 幂等：表已存在则跳过
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS team_approval (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '审批 ID',
  team_id BIGINT NOT NULL COMMENT '所属团队',
  applicant_id BIGINT NOT NULL COMMENT '申请人用户 ID',
  applicant_name VARCHAR(64) NOT NULL COMMENT '申请人账号（冗余保存，成员退出后仍可追溯）',
  host_id BIGINT NOT NULL COMMENT '目标主机',
  host_name VARCHAR(120) NOT NULL COMMENT '目标主机名（冗余，主机删除后仍可追溯）',
  command TEXT NOT NULL COMMENT '申请执行的具体命令',
  reason VARCHAR(500) NOT NULL COMMENT '申请理由（执行原因）',
  risk VARCHAR(16) NOT NULL DEFAULT 'MEDIUM' COMMENT 'LOW / MEDIUM / HIGH，由护栏判定',
  risk_reason VARCHAR(255) NULL COMMENT '风险判定依据（引用了护栏的哪条规则）',
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/APPROVED/REJECTED/EXPIRED/CANCELED',
  reviewer_id BIGINT NULL COMMENT '审批人用户 ID',
  reviewer_name VARCHAR(64) NULL COMMENT '审批人账号',
  reviewed_at DATETIME NULL COMMENT '审批时间',
  review_note VARCHAR(500) NULL COMMENT '审批意见',
  executed_at DATETIME NULL COMMENT '实际执行时间',
  exit_code INT NULL COMMENT '执行退出码',
  exec_output MEDIUMTEXT NULL COMMENT '执行输出（脱敏、截断后保存）',
  exec_error VARCHAR(500) NULL COMMENT '执行失败原因',
  expires_at DATETIME NULL COMMENT '审批截止时间，过期作废',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_approval_team_status (team_id, status, created_at),
  KEY idx_approval_applicant (applicant_id, created_at),
  KEY idx_approval_host (host_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='团队高危操作审批';

-- 校验：
-- SELECT id, team_id, status, host_name, LEFT(command, 60) FROM team_approval ORDER BY id DESC LIMIT 20;
