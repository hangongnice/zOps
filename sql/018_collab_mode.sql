-- ============================================================
-- 018: 会话增加协作方式（单人 / 专家团）
--
-- 旧会话一律按 SOLO 处理，行为与改造前一致。
-- 幂等：先查 information_schema，重复执行无副作用。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'agent_session'
    AND COLUMN_NAME = 'collab_mode'
);

SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE agent_session ADD COLUMN collab_mode VARCHAR(16) NOT NULL DEFAULT ''SOLO'' COMMENT ''SOLO=单人 / PANEL=专家团'' AFTER task_mode',
  'SELECT ''collab_mode 已存在，跳过'' AS msg');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 校验
-- SHOW COLUMNS FROM agent_session LIKE 'collab_mode';
