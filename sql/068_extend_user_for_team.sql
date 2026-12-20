-- ============================================================
-- 068: 扩展用户表支持团队（企业版）（2026-11-11）
--
-- 背景：用户需要关联默认团队，用于登录后自动切换到该团队视图。
--
-- 本次在 sys_user 上补字段：
--   default_team_id  默认团队 ID（可为空，个人版用户为 NULL）
--
-- 幂等：检查列是否存在，已存在则跳过
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS add_user_team_column;
DELIMITER $$
CREATE PROCEDURE add_user_team_column()
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sys_user' AND COLUMN_NAME = 'default_team_id'
  ) THEN
    ALTER TABLE sys_user ADD COLUMN default_team_id BIGINT NULL COMMENT '默认团队 ID';
    ALTER TABLE sys_user ADD KEY idx_user_team (default_team_id);
  END IF;
END$$
DELIMITER ;

CALL add_user_team_column();
DROP PROCEDURE add_user_team_column;

-- 校验：
-- SELECT id, username, email, default_team_id FROM sys_user;
