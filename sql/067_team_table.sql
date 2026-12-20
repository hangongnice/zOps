-- ============================================================
-- 067: 创建团队表（企业版基础）（2026-11-11）
--
-- 背景：企业版需要支持多人协作，将主机、审计等资源按团队组织。
--      个人版用户升级到企业版时，可以选择创建团队或加入现有团队。
--
-- 设计：
--   - team: 团队基本信息
--   - team_member: 团队成员关系（多对多）
--   - 角色三档：ADMIN（管理员）/ OPERATOR（运维）/ READONLY（只读）
--
-- 约束：
--   - 团队名称在系统内唯一
--   - 创建者自动成为 ADMIN
--   - 一个用户可以加入多个团队，但只有一个默认团队
--
-- 幂等：先检查表是否存在，存在则跳过创建
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

-- 团队表
CREATE TABLE IF NOT EXISTS team (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '团队 ID',
  name VARCHAR(64) NOT NULL COMMENT '团队名称',
  description VARCHAR(255) NULL COMMENT '团队描述',
  owner_id BIGINT NOT NULL COMMENT '创建者/所有者 ID',
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  UNIQUE KEY uk_team_name (name),
  KEY idx_team_owner (owner_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='团队表';

-- 团队成员表
CREATE TABLE IF NOT EXISTS team_member (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '记录 ID',
  team_id BIGINT NOT NULL COMMENT '团队 ID',
  user_id BIGINT NOT NULL COMMENT '用户 ID',
  role ENUM('ADMIN', 'OPERATOR', 'READONLY') NOT NULL DEFAULT 'OPERATOR' COMMENT '角色：管理员/运维/只读',
  joined_at DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '加入时间',
  invited_by BIGINT NULL COMMENT '邀请人 ID',
  UNIQUE KEY uk_team_user (team_id, user_id),
  KEY idx_member_user (user_id),
  KEY idx_member_team (team_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='团队成员表';

-- 校验：
-- SELECT * FROM team;
-- SELECT * FROM team_member;
