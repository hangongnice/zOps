-- ============================================================
-- 020: 部署权限申请增加时段与时长
--
-- requested_start：期望开始使用的时间（NULL = 尽快）
-- requested_hours：期望使用多少小时（NULL 或 0 = 由管理员决定 / 永久）
-- 最终有效期仍由管理员批准时决定，这里只是申请人填写的期望值。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

SET @c1 := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'deploy_grant'
    AND COLUMN_NAME = 'requested_start');
SET @ddl := IF(@c1 = 0,
  'ALTER TABLE deploy_grant ADD COLUMN requested_start DATETIME NULL COMMENT ''期望开始时间，NULL=尽快'' AFTER purpose',
  'SELECT ''requested_start 已存在'' AS msg');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @c2 := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'deploy_grant'
    AND COLUMN_NAME = 'requested_hours');
SET @ddl := IF(@c2 = 0,
  'ALTER TABLE deploy_grant ADD COLUMN requested_hours INT NULL COMMENT ''期望时长（小时），NULL 或 0=由管理员决定'' AFTER requested_start',
  'SELECT ''requested_hours 已存在'' AS msg');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- 校验
-- SHOW COLUMNS FROM deploy_grant LIKE 'requested%';
