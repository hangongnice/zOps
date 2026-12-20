-- 在与 106 相同的目标库执行。
CREATE TABLE IF NOT EXISTS release_review (
 run_id CHAR(36) PRIMARY KEY, immediate_request BOOLEAN NOT NULL,
 reviewer_id BIGINT, reviewer VARCHAR(64), reviewed_ms BIGINT, note VARCHAR(240),
 FOREIGN KEY (run_id) REFERENCES release_run(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
