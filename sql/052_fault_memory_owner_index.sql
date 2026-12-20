-- ============================================================
-- 052: 故障经验库补本人列表索引（2026-10-30，评审第 10 条）
--
-- 背景：记忆库列表只查本人经验并按更新时间倒序，
--       WHERE owner_id = ? ORDER BY updated_at DESC，
--       而 fault_memory 现有索引只有 idx_fault_enabled (enabled, updated_at)
--       与全文索引 ft_fault_symptom，owner_id 上没有可用索引。
--
-- 覆盖：(owner_id, updated_at, id) —— 等值定位本人，索引顺序即倒序，
--       同秒并列时由 id 承接游标翻页，全流程不产生 filesort。
--
-- 幂等：MySQL 8 的 CREATE INDEX 不支持 IF NOT EXISTS，
--       按项目惯例查 information_schema.STATISTICS，已存在则跳过。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

SET @idx_exists := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'fault_memory'
    AND INDEX_NAME = 'idx_fault_owner_updated_id'
);

SET @ddl := IF(@idx_exists = 0,
  'CREATE INDEX idx_fault_owner_updated_id ON fault_memory (owner_id, updated_at, id)',
  'SELECT ''idx_fault_owner_updated_id 已存在，跳过'' AS msg');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 校验：
-- EXPLAIN SELECT * FROM fault_memory WHERE owner_id = 1 ORDER BY updated_at DESC;
-- 期望 key = idx_fault_owner_updated_id，Extra 不含 Using filesort。
