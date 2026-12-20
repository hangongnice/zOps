-- ============================================================
-- 030: 用户表增加邮箱，用于注册验证与邮件通知
-- 幂等：information_schema 判断列是否已存在。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'sys_user'
    AND COLUMN_NAME = 'email'
);

SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE sys_user ADD COLUMN email VARCHAR(120) NULL COMMENT ''绑定邮箱'' AFTER nickname',
  'SELECT ''email 已存在，跳过'' AS msg');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 校验
-- SHOW COLUMNS FROM sys_user LIKE 'email';
