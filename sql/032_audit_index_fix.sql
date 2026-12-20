-- ============================================================
-- 032: 修正审计复合索引的列顺序（2026-10-23，评审 M12）
--
-- 背景：025 建的 idx_audit_op_result_created 是
--          (operator, allowed, reject_reason, created_at)
--       但真实查询是「按操作人 + 是否放行 + 时间范围」，WHERE 里没有
--       reject_reason 这个条件。索引列里夹了一个不参与过滤的列，导致
--       created_at 既不能用做范围扫描，也供不了排序 —— 必然 filesort。
--
-- 修法：重建为 (operator, allowed, created_at)，让时间列紧跟在等值条件之后。
-- 幂等：MySQL 8 的 DROP INDEX 不支持 IF EXISTS，这里先查 information_schema，
--       按项目惯例用 PREPARE/EXECUTE 执行。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

SET @has_old := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'command_audit'
    AND INDEX_NAME = 'idx_audit_op_result_created'
);
SET @sql := IF(@has_old > 0,
  'ALTER TABLE command_audit DROP INDEX idx_audit_op_result_created',
  'SELECT ''idx_audit_op_result_created 不存在，跳过删除'' AS msg');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_new := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'command_audit'
    AND INDEX_NAME = 'idx_audit_op_result_created'
);
SET @sql := IF(@has_new = 0,
  'ALTER TABLE command_audit ADD KEY idx_audit_op_result_created (operator, allowed, created_at)',
  'SELECT ''idx_audit_op_result_created 已是新结构，跳过'' AS msg');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 校验：
-- EXPLAIN SELECT * FROM command_audit
--  WHERE operator = 'demo' AND allowed = 0
--    AND created_at BETWEEN '2026-10-01' AND '2026-10-22'
--  ORDER BY created_at DESC;
-- 期望 key = idx_audit_op_result_created，Extra 不含 Using filesort。
