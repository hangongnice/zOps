-- ============================================================
-- 058: 告警规则与告警记录（2026-11-09）
--
-- 背景：057 之前平台没有任何服务器指标，也就没有告警。本次建立
--      「指标 → 阈值规则 → 告警记录」这条最小闭环：
--      MetricCollectService 每轮采集后交给 AlertEngine 判定，
--      越线且连续 N 次才落一条告警，值回落自动置为 resolved。
--
-- 设计取舍：
--   * ops_alert 存规则名与主机名的快照：规则改名、主机删除后历史告警仍可读。
--   * (rule_id, host_id, status) 是"同一条规则在同一台机器上合并累加"的定位键，
--     同一问题不会每分钟刷一条新告警。
--   * 作用域用 all / hosts + 逗号分隔的 id 串：课程设计量级下比建关联表直观，
--     且规则编辑是一次性行为，不存在高频按 id 反查。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS alert_rule (
  id              BIGINT       NOT NULL AUTO_INCREMENT,
  name            VARCHAR(64)  NOT NULL,
  metric          VARCHAR(32)  NOT NULL COMMENT 'cpu / mem / disk / load1',
  comparator      VARCHAR(4)   NOT NULL DEFAULT 'gt' COMMENT 'gt / ge / lt / le',  threshold       DECIMAL(10,2) NOT NULL,
  duration_count  INT          NOT NULL DEFAULT 3 COMMENT '连续 N 次越线才触发，1=立即',
  level           VARCHAR(16)  NOT NULL DEFAULT 'warning' COMMENT 'warning / critical',
  scope           VARCHAR(16)  NOT NULL DEFAULT 'all' COMMENT 'all / hosts',
  target_ids      VARCHAR(1024) NULL COMMENT 'scope=hosts 时的 host.id，逗号分隔',
  enabled         TINYINT      NOT NULL DEFAULT 1,
  created_by      VARCHAR(64)  NULL,
  created_at      DATETIME(3)  NOT NULL,
  updated_at      DATETIME(3)  NOT NULL,
  PRIMARY KEY (id),
  KEY idx_alert_rule_enabled (enabled, metric)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '指标告警规则';

CREATE TABLE IF NOT EXISTS ops_alert (
  id           BIGINT       NOT NULL AUTO_INCREMENT,
  rule_id      BIGINT       NOT NULL,
  rule_name    VARCHAR(64)  NOT NULL COMMENT '触发时的规则名快照',
  host_id      BIGINT       NOT NULL,
  host_name    VARCHAR(64)  NOT NULL COMMENT '触发时的主机名快照',
  metric       VARCHAR(32)  NOT NULL,
  value        DECIMAL(10,2) NULL COMMENT '触发时的值',
  threshold    DECIMAL(10,2) NULL,
  level        VARCHAR(16)  NOT NULL COMMENT 'warning / critical',
  status       VARCHAR(16)  NOT NULL DEFAULT 'open' COMMENT 'open / ack / resolved',
  fire_count   INT          NOT NULL DEFAULT 1 COMMENT '同一条告警累加次数',
  first_at     DATETIME(3)  NOT NULL,
  last_at      DATETIME(3)  NOT NULL,
  resolved_at  DATETIME(3)  NULL,
  ack_by       VARCHAR(64)  NULL,
  ack_at       DATETIME(3)  NULL,
  note         VARCHAR(255) NULL,
  PRIMARY KEY (id),
  KEY idx_alert_status (status, last_at),
  KEY idx_alert_rule_host (rule_id, host_id, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '运维告警记录';

-- 默认规则：让平台首次启动就有可用的告警口径，不必先去规则页手工建。
INSERT INTO alert_rule (name, metric, comparator, threshold, duration_count, level, scope, enabled, created_by, created_at, updated_at)
SELECT 'CPU 使用率过高', 'cpu', 'gt', 85.00, 3, 'warning', 'all', 1, 'system', NOW(3), NOW(3)
WHERE NOT EXISTS (SELECT 1 FROM alert_rule WHERE name = 'CPU 使用率过高');

INSERT INTO alert_rule (name, metric, comparator, threshold, duration_count, level, scope, enabled, created_by, created_at, updated_at)
SELECT '内存使用率过高', 'mem', 'gt', 90.00, 3, 'warning', 'all', 1, 'system', NOW(3), NOW(3)
WHERE NOT EXISTS (SELECT 1 FROM alert_rule WHERE name = '内存使用率过高');

INSERT INTO alert_rule (name, metric, comparator, threshold, duration_count, level, scope, enabled, created_by, created_at, updated_at)
SELECT '磁盘使用率过高', 'disk', 'gt', 90.00, 1, 'critical', 'all', 1, 'system', NOW(3), NOW(3)
WHERE NOT EXISTS (SELECT 1 FROM alert_rule WHERE name = '磁盘使用率过高');

-- 校验：
-- SELECT id, name, metric, comparator, threshold, duration_count, level, enabled FROM alert_rule;
-- SELECT status, level, COUNT(*) FROM ops_alert GROUP BY status, level;
