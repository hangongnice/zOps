USE aiops;

CREATE TABLE IF NOT EXISTS message_gateway_delivery (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    owner_id BIGINT NOT NULL, channel_id VARCHAR(36) NOT NULL, generation BIGINT NOT NULL,
    provider VARCHAR(12) NOT NULL, recipient VARCHAR(200) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    category VARCHAR(16) NOT NULL, event_key VARCHAR(100) NOT NULL, host_id BIGINT NOT NULL, approval_id BIGINT NULL,
    content TEXT NOT NULL, state VARCHAR(12) NOT NULL, reason VARCHAR(160) NOT NULL, attempts INT NOT NULL,
    created_ms BIGINT NOT NULL, updated_ms BIGINT NOT NULL, next_ms BIGINT NOT NULL, expires_ms BIGINT NOT NULL,
    UNIQUE KEY uq_home_event(channel_id,category,event_key,recipient),
    KEY ix_home_due(state,next_ms,id), KEY ix_home_receipt(owner_id,id),
    CONSTRAINT fk_home_delivery_owner FOREIGN KEY(owner_id) REFERENCES sys_user(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
