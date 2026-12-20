-- ============================================================
-- 007: 会话记录使用的模型
--
-- 为什么要记：论文要对比不同模型在故障诊断上的表现（准确率、耗时），
-- 没有这个字段就无法统计"某个模型跑了多少次、效果如何"。
-- 而且在界面切换模型后，历史会话仍能看出当时用的是哪个。
--
-- 幂等：用 information_schema 判断列是否已存在，重复执行无副作用。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_session'
    AND COLUMN_NAME = 'model_used'
);

SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE agent_session ADD COLUMN model_used VARCHAR(64) DEFAULT NULL COMMENT ''本次会话使用的模型名'' AFTER host_id',
  'SELECT ''model_used 已存在，跳过'' AS msg');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 校验：升级后应能看到 model_used 列
-- SELECT id, title, model_used FROM agent_session;
