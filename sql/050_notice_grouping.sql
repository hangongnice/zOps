-- 公告按批次撤回；旧消息保留 NULL，不能从同名标题推断批次。可重复执行。
USE aiops;
SET NAMES utf8mb4;
SET @exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='notification' AND COLUMN_NAME='announcement_id');
SET @ddl := IF(@exists=0, 'ALTER TABLE notification ADD COLUMN announcement_id VARCHAR(36) NULL', 'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
SET @exists := (SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='notification' AND INDEX_NAME='idx_notice_announcement');
SET @ddl := IF(@exists=0, 'CREATE INDEX idx_notice_announcement ON notification (announcement_id)', 'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
SET @exists := (SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='notification' AND INDEX_NAME='idx_notice_user_id');
SET @ddl := IF(@exists=0, 'CREATE INDEX idx_notice_user_id ON notification (user_id, id)', 'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
