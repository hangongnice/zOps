-- ============================================================
-- 021: 站内通知
--
-- 目前用来接收部署权限的审批结果（通过 / 拒绝 / 收回 / 直接授予）。
-- 幂等：重复执行无副作用。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS notification (
  id         BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id    BIGINT NOT NULL COMMENT '接收人',
  title      VARCHAR(120) NOT NULL,
  content    VARCHAR(500),
  type       VARCHAR(32) NOT NULL DEFAULT 'SYSTEM' COMMENT 'DEPLOY_GRANT / SYSTEM',
  is_read    TINYINT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL,
  KEY idx_user_read (user_id, is_read)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='站内通知';

-- 校验
-- SHOW TABLES LIKE 'notification';
