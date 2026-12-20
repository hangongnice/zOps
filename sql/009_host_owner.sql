-- 主机归属：谁添加的谁才能改（2026-10-16）
--
-- 为什么需要这个脚本：主机的增/改/删接口此前【没有任何权限校验】——
-- 任何登录用户都能添加主机（填入任意 SSH 凭据）、改、删。对一个能 SSH
-- 到服务器的产品，这等同于把控制面完全敞开。
--
-- 修复方案是「谁添加的谁才能改」（管理员不受限）。这需要记录创建人，
-- 而 host 表原本没有这个字段，所以要加一列。
--
-- 幂等：用 information_schema 判断列是否已存在，重复执行无副作用。

USE aiops;
SET NAMES utf8mb4;

SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'host' AND COLUMN_NAME = 'created_by'
);

SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE host ADD COLUMN created_by VARCHAR(64) NULL COMMENT ''创建人用户名；为空表示历史数据'' AFTER note',
  'SELECT ''created_by 已存在，跳过'' AS msg');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 历史数据（升级前就存在的主机）created_by 为 NULL。
-- 处理口径：NULL 视为「历史数据」，只有管理员能改；普通用户不改它。
-- 这样既不会让存量主机变成没人管得了的孤儿，也不会把它们暴露给普通用户。
--
-- 校验：升级后应能看到 created_by 列
-- SELECT id, name, created_by FROM host;
