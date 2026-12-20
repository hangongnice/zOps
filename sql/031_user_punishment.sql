-- ============================================================
-- 031: 用户封禁与处罚
--
-- 管理员可对高危操作账号执行「封禁（禁用登录）」或「降权（只读规划）」，
-- 支持到期自动解除；解除时按 prev_value 恢复原状态。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS user_punishment (
  id          BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id     BIGINT NOT NULL,
  operator    VARCHAR(64) NOT NULL COMMENT '执行处罚的管理员',
  kind        VARCHAR(16) NOT NULL COMMENT 'BAN=封禁 / LIMIT=降权',
  reason      VARCHAR(500) NULL,
  prev_value  VARCHAR(64) NULL COMMENT '处罚前的状态，解除时恢复',
  start_at    DATETIME NOT NULL,
  expire_at   DATETIME NULL COMMENT '到期时间；NULL 表示永久',
  active      TINYINT NOT NULL DEFAULT 1,
  created_at  DATETIME NOT NULL,
  KEY idx_punish_user (user_id, active),
  KEY idx_punish_expire (active, expire_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户封禁与处罚';

-- 校验
-- SHOW TABLES LIKE 'user_punishment';
