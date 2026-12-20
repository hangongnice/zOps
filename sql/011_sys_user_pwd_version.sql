-- ====================================================================
-- 011: sys_user 密码版本号（2026-10-16，安全整改 P2-4 可选增强）
--
-- 背景：JWT 验签通过即放行，改密/重置密码不会让旧 token 失效 ——
-- 被盗号的会话无法通过改密夺回。引入 pwd_version：
--   签发时写入 payload（"pv":N），拦截器校验与库中当前值一致；
--   改密/重置密码时递增，旧 token 全部作废。
--
-- 编号说明：010 已被并行分支用于审计索引，本脚本顺延用 011。
--
-- 幂等：用 information_schema 判断列是否已存在，重复执行无副作用
-- （与 009_host_owner.sql 同一套写法）。
-- ====================================================================

USE aiops;
SET NAMES utf8mb4;

SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sys_user' AND COLUMN_NAME = 'pwd_version'
);

SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE sys_user ADD COLUMN pwd_version INT NOT NULL DEFAULT 0 COMMENT ''密码版本号：改密/重置时递增，旧 JWT 全部作废'' AFTER must_change_password',
  'SELECT ''pwd_version 已存在，跳过'' AS msg');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 存量数据 pwd_version 默认 0，与旧 token（无 pv 字段按 0）天然兼容，无需回填。
--
-- 校验：升级后应能看到 pwd_version 列
-- SELECT id, username, pwd_version FROM sys_user;
