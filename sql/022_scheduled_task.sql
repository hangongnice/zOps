-- ============================================================
-- 022: 定时任务
--
-- 到点执行一条只读命令，结果记录在 last_result。
-- 只允许只读命令：定时任务无人值守，写操作风险不可控。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS scheduled_task (
  id           BIGINT PRIMARY KEY AUTO_INCREMENT,
  name         VARCHAR(120) NOT NULL COMMENT '任务名',
  cron_expr    VARCHAR(64) NOT NULL COMMENT 'cron 表达式',
  host_id      BIGINT NOT NULL COMMENT '目标主机',
  command      VARCHAR(1000) NOT NULL COMMENT '执行的只读命令',
  enabled      TINYINT NOT NULL DEFAULT 1,
  created_by   VARCHAR(64) NOT NULL,
  last_run_at  DATETIME NULL,
  last_success TINYINT NULL,
  last_result  TEXT NULL,
  created_at   DATETIME NOT NULL,
  updated_at   DATETIME NOT NULL,
  KEY idx_enabled (enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='定时任务';

-- 校验
-- SHOW TABLES LIKE 'scheduled_task';
