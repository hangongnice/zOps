-- ============================================================
-- 006: 账号体系（角色/启用状态）+ 系统设置
--
-- 2026-10-14 用户要求「新增平台账号密码可自定义功能」。
-- 范围刻意收窄到「管理员/普通用户」两种角色，不做复杂 RBAC 矩阵（理由见设计文档 §5.7）。
--
-- 幂等：加列部分用 information_schema 判断列是否已存在（与 011 同一套写法），
-- 重复执行无副作用。MySQL 的 DDL 会隐式提交，中途失败会留半成品，
-- 所以每一步都要能安全重来。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

-- ---- 给 sys_user 补角色与状态字段 ----
-- status 字段建表时就有（1=启用 0=禁用），这里补角色与最后登录时间。
SET @col_role := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sys_user' AND COLUMN_NAME = 'role'
);
SET @ddl := IF(@col_role = 0,
  'ALTER TABLE sys_user ADD COLUMN role VARCHAR(16) NOT NULL DEFAULT ''USER'' COMMENT ''ADMIN=管理员 USER=普通用户'' AFTER status',
  'SELECT ''role 已存在，跳过'' AS msg');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @col_last_login := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sys_user' AND COLUMN_NAME = 'last_login_at'
);
SET @ddl := IF(@col_last_login = 0,
  'ALTER TABLE sys_user ADD COLUMN last_login_at DATETIME DEFAULT NULL COMMENT ''最后登录时间'' AFTER role',
  'SELECT ''last_login_at 已存在，跳过'' AS msg');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @col_must_change := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sys_user' AND COLUMN_NAME = 'must_change_password'
);
SET @ddl := IF(@col_must_change = 0,
  'ALTER TABLE sys_user ADD COLUMN must_change_password TINYINT NOT NULL DEFAULT 0 COMMENT ''1=管理员重置过密码，用户下次登录需自行修改'' AFTER last_login_at',
  'SELECT ''must_change_password 已存在，跳过'' AS msg');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 仅首次引入 role 列时迁移旧版 admin；重跑不能撤销管理员后来做的降权。
UPDATE sys_user SET role = 'ADMIN' WHERE username = 'admin' AND @col_role = 0;

-- ---- 系统设置（key-value）----
CREATE TABLE IF NOT EXISTS sys_config (
    config_key   VARCHAR(64)  NOT NULL,
    config_value VARCHAR(2000) DEFAULT NULL,
    description  VARCHAR(255) DEFAULT NULL,
    updated_at   DATETIME     NOT NULL,
    PRIMARY KEY (config_key)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT '系统设置';

INSERT INTO sys_config (config_key, config_value, description, updated_at) VALUES
    ('system.name', 'zOps · 智维 AI 服务器运维平台', '系统名称，显示在登录页与侧栏', NOW()),
    ('system.short_name', '智维', '短名称，显示在侧栏 logo 位置', NOW()),
    ('system.logo_emoji', '', '留空使用内置品牌图标', NOW())
ON DUPLICATE KEY UPDATE config_key = config_key;
