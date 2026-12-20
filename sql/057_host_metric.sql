-- ============================================================
-- 057: 主机指标时序表（2026-11-09）
--
-- 背景：平台此前没有任何服务器指标数据，"监控"只体现在被 Prometheus 抓取
--      平台自身的运行状态，方向与运维对象相反。本次建立最小可用的时序采样：
--      每分钟一轮，只存此后端自行推导的百分比与累计字节数，
--      不引入时序数据库，保留 7 天由采集服务自行清理。
--
-- 设计取舍：
--   * 只存 host_id，不做外键：主机删除后历史曲线仍可查（资产台账会保留 id）。
--   * net_* 存的是累计字节（/proc/net/dev 原值），速率由查询端按相邻两点做差，
--     避免"采集间隔抖动"把速率算歪。
--   * (host_id, collected_at) 覆盖「某台机器最近 N 小时」的唯一查询形态。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS host_metric (
  id            BIGINT       NOT NULL AUTO_INCREMENT,
  host_id       BIGINT       NOT NULL COMMENT 'host.id',
  collected_at  DATETIME(3)  NOT NULL COMMENT '采样时刻',
  cpu_pct       DECIMAL(5,2) NULL COMMENT 'CPU 使用率 %',
  mem_pct       DECIMAL(5,2) NULL COMMENT '内存使用率 %',
  disk_pct      DECIMAL(5,2) NULL COMMENT '根分区使用率 %',
  load1         DECIMAL(7,2) NULL COMMENT '1 分钟负载',
  net_rx_bytes  BIGINT       NULL COMMENT '累计接收字节',
  net_tx_bytes  BIGINT       NULL COMMENT '累计发送字节',
  PRIMARY KEY (id),
  KEY idx_host_metric_time (host_id, collected_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '主机指标时序采样';

-- 校验：
-- SELECT host_id, COUNT(*), MIN(collected_at), MAX(collected_at)
-- FROM host_metric GROUP BY host_id;
