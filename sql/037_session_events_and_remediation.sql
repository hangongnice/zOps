-- 037: 关键诊断事件与可恢复、幂等的修复任务；可重复执行
USE aiops;
SET NAMES utf8mb4;
CREATE TABLE IF NOT EXISTS agent_session_event (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  session_id BIGINT NOT NULL,
  event_type VARCHAR(32) NOT NULL,
  payload MEDIUMTEXT NOT NULL,
  created_at DATETIME(6) NOT NULL,
  INDEX idx_session_event (session_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS remediation_task (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  session_id BIGINT NOT NULL,
  report_id BIGINT NOT NULL,
  host_id BIGINT NOT NULL,
  owner_id BIGINT NOT NULL,
  stage VARCHAR(32) NOT NULL,
  fix_result MEDIUMTEXT,
  verify_result MEDIUMTEXT,
  message TEXT,
  created_at DATETIME(6) NOT NULL,
  finished_at DATETIME(6),
  UNIQUE KEY uk_remediation_report (report_id),
  INDEX idx_remediation_session (session_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

