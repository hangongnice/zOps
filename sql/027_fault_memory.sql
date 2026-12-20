-- ============================================================
-- 027: 故障经验库与用户画像
--
-- 故障经验按「症状」做全文检索，命中后注入诊断提示词；
-- 用户画像存结构化偏好条目，每次诊断注入。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS fault_memory (
  id                BIGINT PRIMARY KEY AUTO_INCREMENT,
  symptom           TEXT NOT NULL COMMENT '症状描述（检索用）',
  root_cause        TEXT NOT NULL COMMENT '根因',
  fix_command       TEXT NULL COMMENT '建议修复命令',
  verify_command    TEXT NULL COMMENT '复查命令',
  source_session_id BIGINT NULL,
  host_id           BIGINT NULL,
  fingerprint       CHAR(64) NOT NULL COMMENT '症状+根因的 SHA-256',
  hit_count         INT NOT NULL DEFAULT 0,
  success_count     INT NOT NULL DEFAULT 0,
  failure_count     INT NOT NULL DEFAULT 0,
  enabled           TINYINT NOT NULL DEFAULT 1,
  created_at        DATETIME NOT NULL,
  updated_at        DATETIME NOT NULL,
  UNIQUE KEY uk_fault_fingerprint (fingerprint),
  FULLTEXT KEY ft_fault_symptom (symptom) WITH PARSER ngram,
  KEY idx_fault_enabled (enabled, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='故障经验库';

CREATE TABLE IF NOT EXISTS user_memory (
  id                BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id           BIGINT NOT NULL,
  content           VARCHAR(200) NOT NULL COMMENT '一条偏好，单句',
  category          VARCHAR(32) NOT NULL DEFAULT 'HABIT' COMMENT 'ENV / STYLE / HABIT',
  source_session_id BIGINT NULL,
  enabled           TINYINT NOT NULL DEFAULT 1,
  created_at        DATETIME NOT NULL,
  updated_at        DATETIME NOT NULL,
  KEY idx_user_memory (user_id, enabled, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户画像条目';

-- 校验
-- SHOW TABLES LIKE '%memory%';
