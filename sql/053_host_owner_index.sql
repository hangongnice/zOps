-- ============================================================
-- 053: 主机归属列表索引（2026-11-01，代码审查性能项）
--
-- 背景：普通用户的主机列表只查本人主机并按 id 倒序，
--       WHERE created_by = ? ORDER BY id DESC，
--       而 host 表自 009 增加 created_by 后一直没有索引，
--       主机数增长后每次列表都会走全表扫描。
--
-- 幂等：MySQL 8 的 CREATE INDEX 不支持 IF NOT EXISTS，
--       按项目惯例查 information_schema.STATISTICS，已存在则跳过。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

SET @idx_exists := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'host'
    AND INDEX_NAME = 'idx_host_owner'
);

SET @ddl := IF(@idx_exists = 0,
  'CREATE INDEX idx_host_owner ON host (created_by, id)',
  'SELECT ''idx_host_owner 已存在，跳过'' AS msg');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 校验：
-- EXPLAIN SELECT * FROM host WHERE created_by = 'alice' ORDER BY id DESC;
-- 期望 key = idx_host_owner，Extra 不含 Using filesort。
