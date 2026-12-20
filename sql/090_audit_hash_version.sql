-- 090：新审计哈希版本包含团队快照；旧记录保留 NULL，沿用原算法校验。
USE aiops;
SET NAMES utf8mb4;
SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME = 'command_audit' AND COLUMN_NAME = 'hash_version');
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE command_audit ADD COLUMN hash_version INT NULL COMMENT ''哈希算法版本，NULL 为旧版''',
  'SELECT ''command_audit.hash_version 已存在，跳过'' AS msg');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
