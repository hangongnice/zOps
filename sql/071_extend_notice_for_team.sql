-- ============================================================
-- 071: 扩展通知表支持团队广播（企业版）（2026-11-11）
--
-- 背景：通知需要支持团队级别的广播，比如：
--      - 团队成员触发告警 → 全员收到通知
--      - 管理员发布团队公告
--      - 某台团队主机出现异常
--
-- 本次在 notification 上补字段（站内通知实体 AppNotice 映射的就是这张表）：
--   team_id  所属团队 ID（可为空，NULL = 个人通知）
--   scope    通知范围：PERSONAL（个人）/ TEAM（团队广播）
--
-- 幂等：检查列是否存在，已存在则跳过
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS add_notification_team_columns;
DELIMITER $$
CREATE PROCEDURE add_notification_team_columns()
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'notification' AND COLUMN_NAME = 'team_id'
  ) THEN
    ALTER TABLE notification ADD COLUMN team_id BIGINT NULL COMMENT '所属团队 ID（NULL=个人通知）';
    ALTER TABLE notification ADD KEY idx_notification_team (team_id);
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'notification' AND COLUMN_NAME = 'scope'
  ) THEN
    ALTER TABLE notification ADD COLUMN scope ENUM('PERSONAL', 'TEAM') NOT NULL DEFAULT 'PERSONAL' COMMENT '通知范围';
  END IF;
END$$
DELIMITER ;

CALL add_notification_team_columns();
DROP PROCEDURE add_notification_team_columns;

-- 校验：
-- SELECT id, user_id, team_id, scope, title, created_at FROM notification ORDER BY id DESC LIMIT 10;
