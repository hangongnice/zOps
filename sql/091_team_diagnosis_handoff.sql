-- 091：团队诊断交接，仅存授权分享的脱敏快照，不复制原会话。
USE aiops;
SET NAMES utf8mb4;
CREATE TABLE IF NOT EXISTS team_handoff (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  team_id BIGINT NOT NULL,
  host_id BIGINT NOT NULL,
  host_name VARCHAR(120) NOT NULL,
  sender_id BIGINT NOT NULL,
  sender_name VARCHAR(64) NOT NULL,
  recipient_id BIGINT NOT NULL,
  recipient_name VARCHAR(64) NOT NULL,
  session_id BIGINT NOT NULL,
  report_id BIGINT NOT NULL,
  root_cause TEXT NOT NULL,
  evidence_json MEDIUMTEXT NOT NULL,
  next_step TEXT NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
  created_at DATETIME(3) NOT NULL,
  accepted_at DATETIME(3) NULL,
  reviewed_at DATETIME(3) NULL,
  KEY idx_team_handoff_time (team_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
