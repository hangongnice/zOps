-- 恢复通知失败后跨巡检轮次重试；可重复执行。
USE aiops;
SET NAMES utf8mb4;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='inspection_run' AND COLUMN_NAME='recovery_pending')=0,
 'ALTER TABLE inspection_run ADD COLUMN recovery_pending BOOLEAN NOT NULL DEFAULT FALSE', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
