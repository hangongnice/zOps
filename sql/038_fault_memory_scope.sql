-- 038: 经验默认私有、待验证；旧数据不自动公开或认定有效。可重复执行。
USE aiops;
SET NAMES utf8mb4;
-- 051 之后 published 列已被删除，重复执行本脚本不能把它加回来。
-- 必须在任何 ALTER 之前捕获「owner_id 是否已存在」，用它区分首次执行与重跑。
SET @pre_owner_id = (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='fault_memory' AND COLUMN_NAME='owner_id');
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='fault_memory' AND COLUMN_NAME='owner_id')=0,
  'ALTER TABLE fault_memory ADD COLUMN owner_id BIGINT NULL', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='fault_memory' AND COLUMN_NAME='verified')=0,
  'ALTER TABLE fault_memory ADD COLUMN verified INT NOT NULL DEFAULT 0', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = IF(@pre_owner_id=1,
  'SELECT 1',
  IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='fault_memory' AND COLUMN_NAME='published')=0,
    'ALTER TABLE fault_memory ADD COLUMN published INT NOT NULL DEFAULT 0', 'SELECT 1'));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='fault_memory' AND COLUMN_NAME='verification_note')=0,
  'ALTER TABLE fault_memory ADD COLUMN verification_note VARCHAR(1000) NULL', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
UPDATE fault_memory m
JOIN agent_session s ON s.id = m.source_session_id
JOIN sys_user u ON u.username = s.created_by
SET m.owner_id = u.id WHERE m.owner_id IS NULL;
-- 追溯不到归属的旧经验由 051 统一清理。

