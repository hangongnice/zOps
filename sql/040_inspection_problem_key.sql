-- 巡检独立保存根因，用于区分同等级的新故障。可重复执行。
USE aiops;
SET NAMES utf8mb4;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='inspection_run' AND COLUMN_NAME='problem_key')=0,
 'ALTER TABLE inspection_run ADD COLUMN problem_key VARCHAR(1000) NULL', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
