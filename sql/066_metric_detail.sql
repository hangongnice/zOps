-- ============================================================
-- 066: 指标采样补充明细字段（2026-11-11）
--
-- 背景：总览页的四个环形指标只有百分比，鼠标悬停时没有东西可展开；
--      悬停详情需要展示「1/5/15 分钟负载、CPU 型号与核数、
--      内存总量/已用/可用/Swap、磁盘总量与已用」。
--
-- 本次在 host_metric 上补这些原始量：
--   load5 / load15                    /proc/loadavg 的另两个值
--   mem_total/used/available_bytes    /proc/meminfo
--   swap_total/used_bytes             /proc/meminfo
--   disk_total/used_bytes             df -P /
--   cpu_model / cpu_cores             /proc/cpuinfo
--
-- 只加可空列，历史行保持 NULL，查询端按"没有就是没有"处理。
-- 幂等：MySQL 8 的 ADD COLUMN 不支持 IF NOT EXISTS，
--      按项目惯例查 information_schema.COLUMNS，已存在则跳过。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS add_metric_column;
DELIMITER $$
CREATE PROCEDURE add_metric_column(IN col_name VARCHAR(64), IN ddl TEXT)
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'host_metric' AND COLUMN_NAME = col_name
  ) THEN
    SET @s := ddl;
    PREPARE stmt FROM @s;
    EXECUTE stmt;
    DEALLOCATE PREPARE stmt;
  END IF;
END$$
DELIMITER ;

CALL add_metric_column('load5',               'ALTER TABLE host_metric ADD COLUMN load5 DECIMAL(7,2) NULL COMMENT ''5 分钟负载''');
CALL add_metric_column('load15',              'ALTER TABLE host_metric ADD COLUMN load15 DECIMAL(7,2) NULL COMMENT ''15 分钟负载''');
CALL add_metric_column('mem_total_bytes',     'ALTER TABLE host_metric ADD COLUMN mem_total_bytes BIGINT NULL COMMENT ''内存总量字节''');
CALL add_metric_column('mem_used_bytes',      'ALTER TABLE host_metric ADD COLUMN mem_used_bytes BIGINT NULL COMMENT ''已用内存字节''');
CALL add_metric_column('mem_available_bytes', 'ALTER TABLE host_metric ADD COLUMN mem_available_bytes BIGINT NULL COMMENT ''可用内存字节''');
CALL add_metric_column('swap_total_bytes',    'ALTER TABLE host_metric ADD COLUMN swap_total_bytes BIGINT NULL COMMENT ''Swap 总量字节''');
CALL add_metric_column('swap_used_bytes',     'ALTER TABLE host_metric ADD COLUMN swap_used_bytes BIGINT NULL COMMENT ''Swap 已用字节''');
CALL add_metric_column('disk_total_bytes',    'ALTER TABLE host_metric ADD COLUMN disk_total_bytes BIGINT NULL COMMENT ''根分区总量字节''');
CALL add_metric_column('disk_used_bytes',     'ALTER TABLE host_metric ADD COLUMN disk_used_bytes BIGINT NULL COMMENT ''根分区已用字节''');
CALL add_metric_column('cpu_model',           'ALTER TABLE host_metric ADD COLUMN cpu_model VARCHAR(128) NULL COMMENT ''CPU 型号''');
CALL add_metric_column('cpu_cores',           'ALTER TABLE host_metric ADD COLUMN cpu_cores INT NULL COMMENT ''逻辑核心数''');

DROP PROCEDURE add_metric_column;

-- 校验：
-- SELECT host_id, collected_at, load5, load15, mem_total_bytes, cpu_model, cpu_cores
-- FROM host_metric ORDER BY id DESC LIMIT 5;
