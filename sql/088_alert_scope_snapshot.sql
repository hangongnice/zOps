-- 088：新告警保存发生时的范围和归属。旧记录保持 NULL，不猜测历史归属。
USE aiops;
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS aiops_add_alert_scope_snapshot;
DELIMITER $$
CREATE PROCEDURE aiops_add_alert_scope_snapshot()
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE()
                 AND TABLE_NAME = 'ops_alert' AND COLUMN_NAME = 'alert_scope') THEN
    ALTER TABLE ops_alert ADD COLUMN alert_scope VARCHAR(16) NULL COMMENT 'PERSONAL/OWNER/TEAM';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE()
                 AND TABLE_NAME = 'ops_alert' AND COLUMN_NAME = 'scope_owner_id') THEN
    ALTER TABLE ops_alert ADD COLUMN scope_owner_id BIGINT NULL COMMENT '个人范围的账号 ID 快照';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE()
                 AND TABLE_NAME = 'ops_alert' AND COLUMN_NAME = 'scope_team_id') THEN
    ALTER TABLE ops_alert ADD COLUMN scope_team_id BIGINT NULL COMMENT '团队范围的团队 ID 快照';
  END IF;
END$$
DELIMITER ;
CALL aiops_add_alert_scope_snapshot();
DROP PROCEDURE IF EXISTS aiops_add_alert_scope_snapshot;
