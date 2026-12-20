-- ============================================================
-- 070: 扩展审计表支持团队视图（企业版）（2026-11-11）
--
-- 背景：审计记录需要关联所属团队，方便团队管理员查看团队内的所有操作。
--      个人版用户的审计记录 team_id 为 NULL。
--
-- 本次在 command_audit 上补字段：
--   team_id  所属团队 ID（可为空，NULL = 个人操作）
--
-- 幂等：检查列是否存在，已存在则跳过
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS add_audit_team_column;
DELIMITER $$
CREATE PROCEDURE add_audit_team_column()
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'command_audit' AND COLUMN_NAME = 'team_id'
  ) THEN
    ALTER TABLE command_audit ADD COLUMN team_id BIGINT NULL COMMENT '所属团队 ID（NULL=个人操作）';
    ALTER TABLE command_audit ADD KEY idx_audit_team (team_id);
  END IF;
END$$
DELIMITER ;

CALL add_audit_team_column();
DROP PROCEDURE add_audit_team_column;

-- 校验：
-- SELECT id, username, command, team_id, executed_at FROM command_audit ORDER BY id DESC LIMIT 10;
