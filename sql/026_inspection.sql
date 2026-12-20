-- ============================================================
-- 026: AI 巡检策略与执行记录
--
-- 巡检不存固定检查项：用户只写自然语言关注点，
-- 由 AI 在只读工具池里自行决定查什么。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS inspection_policy (
  id           BIGINT PRIMARY KEY AUTO_INCREMENT,
  name         VARCHAR(120) NOT NULL COMMENT '策略名',
  host_ids     TEXT NOT NULL COMMENT '逗号分隔的主机 ID',
  focus        TEXT NOT NULL COMMENT '自然语言关注点',
  cron_expr    VARCHAR(64) NOT NULL COMMENT '归一后的 6 段 cron',
  enabled      TINYINT NOT NULL DEFAULT 1,
  created_by   VARCHAR(64) NOT NULL,
  last_run_at  DATETIME NULL,
  created_at   DATETIME NOT NULL,
  updated_at   DATETIME NOT NULL,
  KEY idx_policy_enabled (enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI 巡检策略';

CREATE TABLE IF NOT EXISTS inspection_run (
  id           BIGINT PRIMARY KEY AUTO_INCREMENT,
  policy_id    BIGINT NOT NULL,
  host_id      BIGINT NOT NULL,
  session_id   BIGINT NULL COMMENT '对应的诊断会话',
  started_at   DATETIME NOT NULL,
  finished_at  DATETIME NULL,
  status       VARCHAR(16) NOT NULL COMMENT 'NORMAL / ABNORMAL / FAILED',
  severity     VARCHAR(16) NULL COMMENT 'high / medium / low / none',
  summary      VARCHAR(1000) NULL,
  notified_at  DATETIME NULL,
  KEY idx_run_host_started (host_id, started_at),
  KEY idx_run_policy_started (policy_id, started_at),
  KEY idx_run_dedup (host_id, policy_id, started_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI 巡检执行记录';

-- 校验
-- SHOW TABLES LIKE 'inspection%';
