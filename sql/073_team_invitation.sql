-- ============================================================
-- 073: 团队邀请表（企业版）（2026-11-11）
--
-- 背景：邀请成员必须由对方确认，不能由管理员直接把人拉进团队。
-- 流程：管理员创建邀请 → 被邀请人在团队管理页接受/拒绝 → 接受后才写入 team_member。
--
-- 幂等：先检查表是否存在，存在则跳过创建
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS team_invitation (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '邀请 ID',
  team_id BIGINT NOT NULL COMMENT '团队 ID',
  inviter_id BIGINT NOT NULL COMMENT '邀请人用户 ID',
  invitee_id BIGINT NOT NULL COMMENT '被邀请人用户 ID',
  role ENUM('ADMIN', 'OPERATOR', 'READONLY') NOT NULL DEFAULT 'OPERATOR' COMMENT '加入后的角色',
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/ACCEPTED/REJECTED/CANCELED',
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '邀请时间',
  responded_at DATETIME NULL COMMENT '接受/拒绝时间',
  UNIQUE KEY uk_pending_invitation (team_id, invitee_id, status),
  KEY idx_invitation_invitee (invitee_id, status),
  KEY idx_invitation_team (team_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='团队邀请表';

-- 校验：
-- SELECT * FROM team_invitation;
