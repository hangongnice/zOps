-- ============================================================
-- 016: 会话增加任务模式（排障 / 部署）
--
-- 旧会话一律按 DIAGNOSE 处理，行为与改造前一致。
-- 幂等：先查 information_schema，重复执行无副作用。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'agent_session'
    AND COLUMN_NAME = 'task_mode'
);

SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE agent_session ADD COLUMN task_mode VARCHAR(16) NOT NULL DEFAULT ''DIAGNOSE'' COMMENT ''DIAGNOSE=排障 / DEPLOY=部署'' AFTER group_id',
  'SELECT ''task_mode 已存在，跳过'' AS msg');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 校验
-- SHOW COLUMNS FROM agent_session LIKE 'task_mode';
