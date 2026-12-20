-- 044: 按账号控制「文件管理」能力
--
-- 轻堡垒机的文件管理（浏览目录 / 上传 / 下载 / 压缩 / 解压）是变更操作，
-- 之前只有全局开关 + 部署授权两道闸，管理员没法单独关掉某个账号的文件能力。
-- 这里给每个账号加一个开关，默认开启（与改造前行为一致）。
-- 可重复执行。

USE aiops;
SET NAMES utf8mb4;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
               WHERE TABLE_SCHEMA = DATABASE()
                 AND TABLE_NAME = 'sys_user'
                 AND COLUMN_NAME = 'file_access') = 0,
  'ALTER TABLE sys_user ADD COLUMN file_access TINYINT(1) NOT NULL DEFAULT 1 COMMENT ''是否允许使用文件管理（浏览/上传/下载/压缩/解压）'' AFTER max_permission_mode',
  'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
