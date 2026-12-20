-- 会话消息按序存储。旧 transcript 保留，按会话在应用事务内迁移。
CREATE TABLE IF NOT EXISTS agent_message (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    session_id BIGINT NOT NULL,
    seq BIGINT NOT NULL,
    role VARCHAR(32) NOT NULL,
    message_json MEDIUMTEXT NOT NULL,
    UNIQUE KEY uq_agent_message_session_seq (session_id, seq),
    KEY idx_agent_message_session_role_seq (session_id, role, seq),
    CONSTRAINT fk_agent_message_session FOREIGN KEY (session_id) REFERENCES agent_session(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

SET @format_exists = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_session' AND COLUMN_NAME = 'message_format');
SET @format_ddl = IF(@format_exists = 0, 'ALTER TABLE agent_session ADD COLUMN message_format INT NOT NULL DEFAULT 0', 'SELECT 1');
PREPARE format_stmt FROM @format_ddl;
EXECUTE format_stmt;
DEALLOCATE PREPARE format_stmt;

SET @seq_exists = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_session' AND COLUMN_NAME = 'next_message_seq');
SET @seq_ddl = IF(@seq_exists = 0, 'ALTER TABLE agent_session ADD COLUMN next_message_seq BIGINT NOT NULL DEFAULT 0', 'SELECT 1');
PREPARE seq_stmt FROM @seq_ddl;
EXECUTE seq_stmt;
DEALLOCATE PREPARE seq_stmt;
