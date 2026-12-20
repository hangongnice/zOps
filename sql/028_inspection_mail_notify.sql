-- ============================================================
-- 028: 巡检策略增加「异常时发送邮件」开关
--
-- 站内通知始终发送；邮件可按策略单独关闭，
-- 避免深夜巡检把不关心邮件的策略也推送到邮箱。
-- 幂等：MySQL 8 的 ADD COLUMN 不支持 IF NOT EXISTS，按项目惯例
-- 用 information_schema 判断列是否已存在。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'inspection_policy'
    AND COLUMN_NAME = 'mail_notify'
);

SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE inspection_policy ADD COLUMN mail_notify TINYINT NOT NULL DEFAULT 1 COMMENT ''异常时发送邮件'' AFTER enabled',
  'SELECT ''mail_notify 已存在，跳过'' AS msg');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 校验
-- SHOW COLUMNS FROM inspection_policy LIKE 'mail_notify';
