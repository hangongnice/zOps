-- 092：共享经验和团队规范按运维组隔离。历史私人记忆不自动转入团队。
USE aiops;
SET NAMES utf8mb4;
DROP PROCEDURE IF EXISTS aiops_add_team_memory;
DELIMITER $$
CREATE PROCEDURE aiops_add_team_memory()
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'fault_memory' AND COLUMN_NAME = 'team_id') THEN
    ALTER TABLE fault_memory ADD COLUMN team_id BIGINT NULL COMMENT '所属运维组，NULL 为个人记忆';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user_memory' AND COLUMN_NAME = 'team_id') THEN
    ALTER TABLE user_memory ADD COLUMN team_id BIGINT NULL COMMENT '所属运维组，NULL 为个人画像';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'fault_memory' AND INDEX_NAME = 'idx_fault_memory_team') THEN
    CREATE INDEX idx_fault_memory_team ON fault_memory(team_id, updated_at);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user_memory' AND INDEX_NAME = 'idx_user_memory_team') THEN
    CREATE INDEX idx_user_memory_team ON user_memory(team_id, updated_at);
  END IF;
END$$
DELIMITER ;
CALL aiops_add_team_memory();
DROP PROCEDURE IF EXISTS aiops_add_team_memory;
