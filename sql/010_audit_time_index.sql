-- 审计表全局时间索引（2026-10-16）
--
-- 为什么需要这个脚本：command_audit 此前只有 (host_id, created_at) 与
-- (operator) 两个索引。审计页最常用的查法是按时间范围做【全局】查询
-- （不带 host 过滤），这种查询命中不了 (host_id, created_at) 的最左前缀，
-- 随审计量增长会退化为全表扫描。
--
-- 幂等：MySQL 8 的 ALTER TABLE ADD KEY 不支持 IF NOT EXISTS，按项目惯例
-- 用 information_schema 判断索引是否已存在，重复执行无副作用。

USE aiops;
SET NAMES utf8mb4;

SET @idx_exists := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'command_audit'
    AND INDEX_NAME = 'idx_audit_created'
);

SET @ddl := IF(@idx_exists = 0,
  'ALTER TABLE command_audit ADD KEY idx_audit_created (created_at)',
  'SELECT ''idx_audit_created 已存在，跳过'' AS msg');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 校验：审计页按时间范围的全局查询应命中该索引（type 应为 range）
-- EXPLAIN SELECT * FROM command_audit WHERE created_at BETWEEN '2026-10-01' AND '2026-10-16';
