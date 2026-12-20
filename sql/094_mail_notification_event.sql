-- 邮件提醒场景；旧队列没有场景，继续按原有总开关处理。
SET @event_column_exists = (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'mail_outbox' AND COLUMN_NAME = 'event_type');
SET @event_ddl = IF(@event_column_exists = 0,
    'ALTER TABLE mail_outbox ADD COLUMN event_type VARCHAR(16) NULL AFTER user_id', 'SELECT 1');
PREPARE event_stmt FROM @event_ddl;
EXECUTE event_stmt;
DEALLOCATE PREPARE event_stmt;
