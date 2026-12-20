-- ============================================================
-- 025: 审计表补两条复合索引（2026-10-22）
--
-- 背景：command_audit 现有 idx_audit_host_created (host_id, created_at)、
-- idx_audit_operator (operator)、idx_audit_created (created_at) 三个索引。
-- 审计页有两种高频查法命中不了它们的最左前缀：
--
--   1. 按来源筛选 + 时间范围：WHERE source = ? AND created_at BETWEEN ? AND ?
--      → 命中不了 (host_id, created_at)，只能走 idx_audit_created 再回表过滤 source
--
--   2. 按操作人看「被拦截的记录」：WHERE operator = ? AND allowed = 0
--        AND created_at BETWEEN ? AND ? ORDER BY created_at DESC
--      → idx_audit_operator 只能定位到 operator，allowed / reject_reason
--        与排序仍要回表逐行判断
--
-- 幂等：MySQL 8 的 ALTER TABLE ADD KEY 不支持 IF NOT EXISTS，
-- 按项目惯例用 information_schema 判断索引是否已存在，重复执行无副作用。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

-- 1) 来源 + 时间
SET @idx_source := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'command_audit'
    AND INDEX_NAME = 'idx_audit_source_created'
);

SET @ddl := IF(@idx_source = 0,
  'ALTER TABLE command_audit ADD KEY idx_audit_source_created (source, created_at)',
  'SELECT ''idx_audit_source_created 已存在，跳过'' AS msg');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 2) 操作人 + 是否放行 + 拒绝原因 + 时间
SET @idx_result := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'command_audit'
    AND INDEX_NAME = 'idx_audit_op_result_created'
);

SET @ddl := IF(@idx_result = 0,
  'ALTER TABLE command_audit ADD KEY idx_audit_op_result_created (operator, allowed, reject_reason, created_at)',
  'SELECT ''idx_audit_op_result_created 已存在，跳过'' AS msg');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 校验：
-- EXPLAIN SELECT * FROM command_audit
--   WHERE source = 'AGENT' AND created_at BETWEEN '2026-10-01' AND '2026-10-22';
-- 期望 type=range、key=idx_audit_source_created。
--
-- EXPLAIN SELECT * FROM command_audit
--   WHERE operator = 'demo' AND allowed = 0
--     AND created_at BETWEEN '2026-10-01' AND '2026-10-22'
--   ORDER BY created_at DESC;
-- 期望 key=idx_audit_op_result_created，且 Extra 中不含 Using filesort。
