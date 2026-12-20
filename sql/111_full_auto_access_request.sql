-- 111：团队版「全自动完全放行」成员权限审批表
CREATE TABLE IF NOT EXISTS full_auto_access_request (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    username VARCHAR(64) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    requested_hours INT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    reviewer_id BIGINT NULL,
    reviewer_name VARCHAR(64) NULL,
    review_note VARCHAR(500) NULL,
    reviewed_at DATETIME NULL,
    expires_at DATETIME NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    KEY idx_full_auto_req_status (status, created_at),
    KEY idx_full_auto_req_user (user_id, status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
