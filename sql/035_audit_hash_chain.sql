-- ============================================================
-- 035: 审计哈希链（防篡改）
--
-- 每条审计记录保存上一条的哈希与本条内容的 SHA-256。
-- 中间任何一条被改或被删，下一条的 prev_hash 就对不上。
-- 只在管理员开启「审计防篡改」后写入；开启前的历史记录保持 NULL。
-- 幂等：information_schema 判断列是否已存在。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'command_audit'
    AND COLUMN_NAME = 'prev_hash'
);
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE command_audit ADD COLUMN prev_hash CHAR(64) NULL COMMENT ''上一条的 entry_hash；链首为 NULL'' AFTER created_at',
  'SELECT ''prev_hash 已存在，跳过'' AS msg');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'command_audit'
    AND COLUMN_NAME = 'entry_hash'
);
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE command_audit ADD COLUMN entry_hash CHAR(64) NULL COMMENT ''本条记录的 SHA-256'' AFTER prev_hash',
  'SELECT ''entry_hash 已存在，跳过'' AS msg');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 校验
-- SHOW COLUMNS FROM command_audit LIKE 'prev_hash';
-- SHOW COLUMNS FROM command_audit LIKE 'entry_hash';
