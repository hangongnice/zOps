CREATE TABLE IF NOT EXISTS registration_invitation (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    code_hash VARCHAR(64) NOT NULL,
    code_suffix VARCHAR(4) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    used_by BIGINT NULL,
    used_at DATETIME(6) NULL,
    revoked_at DATETIME(6) NULL,
    UNIQUE KEY uq_registration_invitation_code (code_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS team_join_request (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    team_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    created_at DATETIME(6) NOT NULL,
    reviewed_by BIGINT NULL,
    reviewed_at DATETIME(6) NULL,
    pending_slot TINYINT GENERATED ALWAYS AS (CASE WHEN status = 'PENDING' THEN 1 ELSE NULL END) STORED,
    UNIQUE KEY uq_team_join_pending (team_id, user_id, pending_slot),
    KEY idx_team_join_user (user_id, status),
    KEY idx_team_join_team (team_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

SET @selection_exists = (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sys_user' AND COLUMN_NAME = 'team_selection_required');
SET @selection_ddl = IF(@selection_exists = 0,
    'ALTER TABLE sys_user ADD COLUMN team_selection_required TINYINT(1) NOT NULL DEFAULT 0', 'SELECT 1');
PREPARE selection_stmt FROM @selection_ddl;
EXECUTE selection_stmt;
DEALLOCATE PREPARE selection_stmt;
