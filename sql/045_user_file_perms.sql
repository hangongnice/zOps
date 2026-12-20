-- 045: 文件管理细化为按操作授权
--
-- 044 只有一个总开关（file_access），管理员没法做到「只让这个账号下载、不许上传」。
-- 这里加一个权限集字段，逗号分隔，可取值：
--   list     浏览目录
--   upload   上传
--   download 下载
--   compress 压缩
--   extract  解压
--
-- 默认全开，与 044 的行为一致。file_access 保留但不再参与判定（历史兼容）。
-- 可重复执行。

USE aiops;
SET NAMES utf8mb4;

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
               WHERE TABLE_SCHEMA = DATABASE()
                 AND TABLE_NAME = 'sys_user'
                 AND COLUMN_NAME = 'file_perms') = 0,
  'ALTER TABLE sys_user ADD COLUMN file_perms VARCHAR(128) NOT NULL DEFAULT ''list,upload,download,compress,extract'' COMMENT ''文件管理权限集，逗号分隔'' AFTER file_access',
  'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 044 里被整体关闭的账号，迁移后也应没有任何文件权限
UPDATE sys_user SET file_perms = '' WHERE file_access = 0;
