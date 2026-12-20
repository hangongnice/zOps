-- 通知邮件持久化队列，可重复执行。
USE aiops;
SET NAMES utf8mb4;
CREATE TABLE IF NOT EXISTS mail_outbox (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 user_id BIGINT NOT NULL,
 subject_enc TEXT NOT NULL,
 body_enc MEDIUMTEXT NOT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
 attempts INT NOT NULL DEFAULT 0,
 next_attempt_at DATETIME(6) NOT NULL,
 created_at DATETIME(6) NOT NULL,
 finished_at DATETIME(6) NULL,
 INDEX idx_mail_outbox_due(status, next_attempt_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
