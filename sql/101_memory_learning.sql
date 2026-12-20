-- 101：保留经验的适用范围、步骤、证据、修订和引用记录。历史条目从版本 1 开始。
SET NAMES utf8mb4;
DROP PROCEDURE IF EXISTS aiops_memory_learning;
DELIMITER $$
CREATE PROCEDURE aiops_memory_learning()
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='fault_memory' AND COLUMN_NAME='applicability') THEN
    ALTER TABLE fault_memory ADD COLUMN applicability TEXT NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='fault_memory' AND COLUMN_NAME='learning_steps') THEN
    ALTER TABLE fault_memory ADD COLUMN learning_steps TEXT NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='fault_memory' AND COLUMN_NAME='evidence') THEN
    ALTER TABLE fault_memory ADD COLUMN evidence TEXT NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='fault_memory' AND COLUMN_NAME='revision') THEN
    ALTER TABLE fault_memory ADD COLUMN revision INT NOT NULL DEFAULT 1;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='fault_memory' AND COLUMN_NAME='row_version') THEN
    ALTER TABLE fault_memory ADD COLUMN row_version BIGINT NOT NULL DEFAULT 0;
  END IF;
END$$
DELIMITER ;
CALL aiops_memory_learning();
DROP PROCEDURE IF EXISTS aiops_memory_learning;
CREATE TABLE IF NOT EXISTS memory_event (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  memory_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  team_id BIGINT NULL,
  session_id BIGINT NULL,
  revision INT NOT NULL,
  action VARCHAR(24) NOT NULL,
  note VARCHAR(1000) NOT NULL,
  snapshot TEXT NOT NULL,
  event_key VARCHAR(64) NOT NULL,
  created_at TIMESTAMP(6) NOT NULL,
  UNIQUE KEY uk_memory_event_key (event_key),
  KEY idx_memory_event_memory (memory_id, id),
  KEY idx_memory_event_user (user_id, team_id, id),
  KEY idx_memory_event_team (team_id, id),
  KEY idx_memory_event_session (session_id, action, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
