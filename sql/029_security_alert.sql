-- ============================================================
-- 029: 安全告警（护栏连续触发 / 硬底线试探）
--
-- 护栏不只是过滤器，也是传感器：挡住命令的同时，
-- 把「有人在反复试探」这件事报给管理员。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS security_alert (
  id           BIGINT PRIMARY KEY AUTO_INCREMENT,
  operator     VARCHAR(64) NOT NULL COMMENT '触发者用户名',
  kind         VARCHAR(32) NOT NULL COMMENT 'REPEATED_REJECT / HARD_BLOCK_PROBE',
  detail       VARCHAR(500) NULL,
  hit_count    INT NOT NULL DEFAULT 0,
  created_at   DATETIME NOT NULL,
  KEY idx_alert_operator_time (operator, created_at),
  KEY idx_alert_time (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='安全告警';

-- 校验
-- SHOW TABLES LIKE 'security_alert';
