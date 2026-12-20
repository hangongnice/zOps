CREATE TABLE IF NOT EXISTS distributed_task_lease (
    lease_key VARCHAR(96) NOT NULL PRIMARY KEY,
    owner_id VARCHAR(96) NOT NULL,
    lease_until DATETIME(3) NOT NULL,
    fencing_token BIGINT NOT NULL DEFAULT 1,
    updated_at DATETIME(3) NOT NULL,
    INDEX idx_lease_until (lease_until)
);

CREATE TABLE IF NOT EXISTS audit_chain_head (
    scope_key VARCHAR(64) NOT NULL PRIMARY KEY,
    last_audit_id BIGINT NOT NULL DEFAULT 0,
    last_hash VARCHAR(64) NULL,
    updated_at DATETIME(3) NOT NULL
);

INSERT IGNORE INTO audit_chain_head (scope_key, last_audit_id, last_hash, updated_at)
VALUES ('global', 0, NULL, NOW(3));
