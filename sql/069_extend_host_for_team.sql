-- ============================================================
-- 069: 扩展主机表支持团队归属（企业版）（2026-11-11）
--
-- 背景：主机需要关联所属团队，团队成员共享查看和操作权限。
--      个人版用户的主机 team_id 为 NULL，保持向后兼容。
--
-- 本次在 host 上补字段：
--   team_id  所属团队 ID（可为空，NULL = 个人主机）
--
-- 幂等：检查列是否存在，已存在则跳过
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS add_host_team_column;
DELIMITER $$
CREATE PROCEDURE add_host_team_column()
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'host' AND COLUMN_NAME = 'team_id'
  ) THEN
    ALTER TABLE host ADD COLUMN team_id BIGINT NULL COMMENT '所属团队 ID（NULL=个人主机）';
    ALTER TABLE host ADD KEY idx_host_team (team_id);
  END IF;
END$$
DELIMITER ;

CALL add_host_team_column();
DROP PROCEDURE add_host_team_column;

-- 校验：
-- SELECT id, name, address, created_by, team_id FROM host;
