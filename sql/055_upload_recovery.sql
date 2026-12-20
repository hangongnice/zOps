-- 上传完整性、完成结果重放及附件恢复关联。可重复执行。
USE aiops;
SET NAMES utf8mb4;
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='upload_session' AND COLUMN_NAME='content_hash'), 'SELECT 1', 'ALTER TABLE upload_session ADD content_hash VARCHAR(64) NULL');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='upload_session' AND COLUMN_NAME='result_json'), 'SELECT 1', 'ALTER TABLE upload_session ADD result_json MEDIUMTEXT NULL');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='agent_attachment' AND COLUMN_NAME='upload_id'), 'SELECT 1', 'ALTER TABLE agent_attachment ADD upload_id VARCHAR(36) NULL');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='agent_attachment' AND INDEX_NAME='uk_attachment_upload'), 'SELECT 1', 'CREATE UNIQUE INDEX uk_attachment_upload ON agent_attachment(upload_id)');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='agent_attachment' AND INDEX_NAME='idx_attachment_parse'), 'SELECT 1', 'CREATE INDEX idx_attachment_parse ON agent_attachment(parse_status, created_at, id)');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
