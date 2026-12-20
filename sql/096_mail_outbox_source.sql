-- 待发邮件记录来源与资产归属快照；无法重建来源的历史待发邮件受控取消。
SET @exists_col = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='mail_outbox' AND COLUMN_NAME='source_type');
SET @ddl = IF(@exists_col=0, 'ALTER TABLE mail_outbox ADD COLUMN source_type VARCHAR(16) NULL', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @exists_col = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='mail_outbox' AND COLUMN_NAME='source_id');
SET @ddl = IF(@exists_col=0, 'ALTER TABLE mail_outbox ADD COLUMN source_id BIGINT NULL', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @exists_col = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='mail_outbox' AND COLUMN_NAME='source_host_id');
SET @ddl = IF(@exists_col=0, 'ALTER TABLE mail_outbox ADD COLUMN source_host_id BIGINT NULL', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @exists_col = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='mail_outbox' AND COLUMN_NAME='source_team_id');
SET @ddl = IF(@exists_col=0, 'ALTER TABLE mail_outbox ADD COLUMN source_team_id BIGINT NULL', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @exists_col = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='mail_outbox' AND COLUMN_NAME='source_host_owner');
SET @ddl = IF(@exists_col=0, 'ALTER TABLE mail_outbox ADD COLUMN source_host_owner VARCHAR(64) NULL', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @exists_col = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='mail_outbox' AND COLUMN_NAME='cancel_reason');
SET @ddl = IF(@exists_col=0, 'ALTER TABLE mail_outbox ADD COLUMN cancel_reason VARCHAR(128) NULL', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
UPDATE mail_outbox SET status='CANCELLED', cancel_reason='旧邮件缺少来源，无法确认权限', finished_at=CURRENT_TIMESTAMP WHERE status='PENDING' AND source_type IS NULL;

-- 单次修复历史系统消息中曾直接写入的原始文本，团队消息原先已转义，不重复处理。
SET @exists_col = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='notification' AND COLUMN_NAME='content_format');
SET @ddl = IF(@exists_col=0, 'ALTER TABLE notification ADD COLUMN content_format VARCHAR(16) NULL', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
UPDATE notification SET content=REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(content, '&', '&amp;'), '<', '&lt;'), '>', '&gt;'), '"', '&quot;'), CHAR(39), '&#39;'), content_format='ESCAPED'
WHERE content_format IS NULL AND team_id IS NULL AND type IN ('ALERT_PERSONAL', 'ALERT_GOVERNANCE', 'security', 'INVITE');
UPDATE notification SET content_format='LEGACY' WHERE content_format IS NULL;
