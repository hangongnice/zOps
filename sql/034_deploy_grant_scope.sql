-- ============================================================
-- 034: 部署授权支持按资产（主机）限定范围
--
-- scope = ALL   该用户的全部主机（默认，保持旧行为）
-- scope = HOSTS 仅限 host_ids 里列出的主机
-- 只在管理员开启「按资产授权」后参与判定。
-- 幂等：information_schema 判断列是否已存在。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'deploy_grant'
    AND COLUMN_NAME = 'scope'
);
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE deploy_grant ADD COLUMN scope VARCHAR(16) NOT NULL DEFAULT ''ALL'' COMMENT ''ALL=全部主机 / HOSTS=指定主机'' AFTER expires_at',
  'SELECT ''scope 已存在，跳过'' AS msg');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'deploy_grant'
    AND COLUMN_NAME = 'host_ids'
);
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE deploy_grant ADD COLUMN host_ids TEXT NULL COMMENT ''scope=HOSTS 时的主机 id，逗号分隔'' AFTER scope',
  'SELECT ''host_ids 已存在，跳过'' AS msg');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 校验
-- SHOW COLUMNS FROM deploy_grant LIKE 'scope';
-- SHOW COLUMNS FROM deploy_grant LIKE 'host_ids';
