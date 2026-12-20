-- ============================================================
-- 086：主机监控历史（磁盘 I/O 与按设备累计计数）
--
-- 背景：监控页要从「最新状态表」升级为可按时间范围查看的历史曲线，
--      并支持按磁盘 / 网卡筛选。原有 host_metric 只存了网络合计累计值，
--      既分不出是哪块网卡，也没有磁盘读写量。
--
-- 设计：
--   * net_json / disk_json 存设备名到累计计数的 JSON 快照，例如
--     {"eth0":{"rx":123,"tx":456}}、{"sda":{"r":1,"w":2,"rc":3,"wc":4}}。
--     不存原始 /proc 文本：原始文本十倍大且没有查询场景。
--   * disk_read_bytes / disk_write_bytes 是整盘合计，给不需要按设备筛选的
--     查询与导出直接用，避免每行都解 JSON。
--   * 全部可空：迁移前的老记录没有这些值，查询时按「暂无数据」处理。
--
-- 幂等：列已存在则跳过
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS aiops_add_metric_history_columns;
DELIMITER $$
CREATE PROCEDURE aiops_add_metric_history_columns()
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'host_metric'
                   AND COLUMN_NAME = 'disk_read_bytes') THEN
    ALTER TABLE host_metric ADD COLUMN disk_read_bytes BIGINT NULL COMMENT '整盘累计读字节' AFTER net_tx_bytes;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'host_metric'
                   AND COLUMN_NAME = 'disk_write_bytes') THEN
    ALTER TABLE host_metric ADD COLUMN disk_write_bytes BIGINT NULL COMMENT '整盘累计写字节' AFTER disk_read_bytes;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'host_metric'
                   AND COLUMN_NAME = 'disk_reads') THEN
    ALTER TABLE host_metric ADD COLUMN disk_reads BIGINT NULL COMMENT '整盘累计读次数' AFTER disk_write_bytes;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'host_metric'
                   AND COLUMN_NAME = 'disk_writes') THEN
    ALTER TABLE host_metric ADD COLUMN disk_writes BIGINT NULL COMMENT '整盘累计写次数' AFTER disk_reads;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'host_metric'
                   AND COLUMN_NAME = 'net_json') THEN
    ALTER TABLE host_metric ADD COLUMN net_json TEXT NULL COMMENT '按网卡的累计收发字节 JSON';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'host_metric'
                   AND COLUMN_NAME = 'disk_json') THEN
    ALTER TABLE host_metric ADD COLUMN disk_json TEXT NULL COMMENT '按整盘的累计读写计数 JSON';
  END IF;
END$$
DELIMITER ;

CALL aiops_add_metric_history_columns();
DROP PROCEDURE IF EXISTS aiops_add_metric_history_columns;

-- ============================================================
-- 校验
-- ============================================================
SELECT IF(
  (SELECT COUNT(*) FROM information_schema.COLUMNS
   WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'host_metric'
     AND COLUMN_NAME IN ('disk_read_bytes', 'disk_write_bytes', 'disk_reads',
                         'disk_writes', 'net_json', 'disk_json')) = 6,
  '086 OK：host_metric 已补充磁盘与按设备计数列',
  '086 失败：host_metric 缺少监控历史列') AS result;
