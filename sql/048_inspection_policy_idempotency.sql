-- 048：巡检策略创建幂等，允许超时后用同一请求标识安全重试。
-- 旧数据保留 NULL；唯一索引只约束同一账号下非 NULL 的请求标识。
USE aiops;
SET NAMES utf8mb4;

SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'inspection_policy' AND COLUMN_NAME = 'creation_key');
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE inspection_policy ADD COLUMN creation_key VARCHAR(36) NULL',
  'SELECT ''creation_key 已存在，跳过'' AS msg');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'inspection_policy' AND COLUMN_NAME = 'creation_fingerprint');
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE inspection_policy ADD COLUMN creation_fingerprint CHAR(64) NULL',
  'SELECT ''creation_fingerprint 已存在，跳过'' AS msg');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @idx_exists := (SELECT COUNT(DISTINCT INDEX_NAME) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'inspection_policy'
    AND INDEX_NAME = 'uk_inspection_policy_owner_request');
SET @ddl := IF(@idx_exists = 0,
  'ALTER TABLE inspection_policy ADD UNIQUE KEY uk_inspection_policy_owner_request (created_by, creation_key)',
  'SELECT ''uk_inspection_policy_owner_request 已存在，跳过'' AS msg');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
