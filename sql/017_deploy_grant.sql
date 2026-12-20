-- ============================================================
-- 017: 部署权限
--
-- 1) sys_user 增加执行模式天花板：用户自选模式不能超过它。
-- 2) 新建 deploy_grant：记录「申请 → 审批 → 到期/收回」的全过程。
--
-- 幂等：重复执行无副作用。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

-- ---------- 1. 执行模式天花板 ----------
SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'sys_user'
    AND COLUMN_NAME = 'max_permission_mode'
);

SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE sys_user ADD COLUMN max_permission_mode VARCHAR(24) NOT NULL DEFAULT ''bypassPermissions'' COMMENT ''执行模式天花板；默认不限制，管理员按需收紧'' AFTER role',
  'SELECT ''max_permission_mode 已存在，跳过'' AS msg');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------- 2. 部署权限申请与授权 ----------
CREATE TABLE IF NOT EXISTS deploy_grant (
  id            BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id       BIGINT NOT NULL COMMENT '申请人',
  status        VARCHAR(16) NOT NULL COMMENT 'PENDING/APPROVED/REJECTED/EXPIRED/REVOKED',
  purpose       VARCHAR(500) NOT NULL COMMENT '申请用途',
  plan_text     TEXT COMMENT '施工计划（Markdown）',
  requested_at  DATETIME NOT NULL COMMENT '申请时间',
  reviewed_by   VARCHAR(64) COMMENT '审批人',
  reviewed_at   DATETIME COMMENT '审批时间',
  review_note   VARCHAR(500) COMMENT '拒绝理由 / 审批备注',
  expires_at    DATETIME COMMENT '到期时间，NULL 表示永久',
  created_at    DATETIME NOT NULL,
  updated_at    DATETIME NOT NULL,
  KEY idx_user_status (user_id, status),
  KEY idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='部署权限申请与授权';

-- 校验
-- SHOW COLUMNS FROM sys_user LIKE 'max_permission_mode';
-- SHOW TABLES LIKE 'deploy_grant';
