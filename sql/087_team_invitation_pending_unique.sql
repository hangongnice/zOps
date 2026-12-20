-- 087：只约束待处理邀请，允许保留多轮已处理历史。
-- 依赖 073。旧唯一键已保证同一团队和受邀人最多一条 PENDING。
USE aiops;
SET NAMES utf8mb4;

SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'team_invitation' AND COLUMN_NAME = 'pending_slot');
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE team_invitation ADD COLUMN pending_slot TINYINT GENERATED ALWAYS AS (CASE WHEN status = ''PENDING'' THEN 1 ELSE NULL END) STORED',
  'SELECT ''team_invitation.pending_slot 已存在，跳过'' AS msg');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @old_index := (SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'team_invitation' AND INDEX_NAME = 'uk_pending_invitation');
SET @index_columns := (SELECT GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX)
  FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'team_invitation' AND INDEX_NAME = 'uk_pending_invitation');
SET @ddl := CASE
  WHEN @old_index = 0 THEN 'ALTER TABLE team_invitation ADD UNIQUE KEY uk_pending_invitation (team_id, invitee_id, pending_slot)'
  WHEN @index_columns <> 'team_id,invitee_id,pending_slot' THEN 'ALTER TABLE team_invitation DROP INDEX uk_pending_invitation, ADD UNIQUE KEY uk_pending_invitation (team_id, invitee_id, pending_slot)'
  ELSE 'SELECT ''uk_pending_invitation 已更新，跳过'' AS msg'
END;
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
