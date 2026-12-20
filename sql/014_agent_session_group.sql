-- ============================================================
-- 014: 排查会话记录所选业务对象
--
-- 诊断时如果选择了某个资源对象，把对象 id 记在会话上，
-- 后续轮次和重新打开会话时仍能恢复「只在该组主机内排查」的范围。
-- 幂等：先查 information_schema，重复执行无副作用。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'agent_session'
    AND COLUMN_NAME = 'group_id'
);

SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE agent_session ADD COLUMN group_id BIGINT DEFAULT NULL COMMENT ''所选业务对象 id'' AFTER host_id',
  'SELECT ''group_id 已存在，跳过'' AS msg');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 校验
-- SHOW COLUMNS FROM agent_session LIKE 'group_id';
