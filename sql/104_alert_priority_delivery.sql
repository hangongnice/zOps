USE aiops;

SET @stmt = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='alert_rule' AND column_name='priority'), 'SELECT 1', 'ALTER TABLE alert_rule ADD COLUMN priority VARCHAR(2) NULL');
PREPARE alter_alert_scope FROM @stmt;
EXECUTE alter_alert_scope;
DEALLOCATE PREPARE alter_alert_scope;

SET @stmt = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='ops_alert' AND column_name='priority'), 'SELECT 1', 'ALTER TABLE ops_alert ADD COLUMN priority VARCHAR(2) NULL');
PREPARE alter_alert_scope FROM @stmt;
EXECUTE alter_alert_scope;
DEALLOCATE PREPARE alter_alert_scope;

SET @stmt = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='ops_alert' AND column_name='trigger_comparator'), 'SELECT 1', 'ALTER TABLE ops_alert ADD COLUMN trigger_comparator VARCHAR(4) NULL');
PREPARE alter_alert_scope FROM @stmt;
EXECUTE alter_alert_scope;
DEALLOCATE PREPARE alter_alert_scope;

CREATE TABLE IF NOT EXISTS alert_push_route (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, owner_id BIGINT NOT NULL, priority VARCHAR(2) NOT NULL,
 channel_id VARCHAR(36) NOT NULL, provider VARCHAR(12) NOT NULL, recipient VARCHAR(200) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL, generation BIGINT NOT NULL,
 UNIQUE KEY uq_alert_push_route(owner_id,priority,channel_id,recipient), KEY ix_alert_routes_priority(priority),
 CONSTRAINT fk_alert_route_channel FOREIGN KEY(channel_id) REFERENCES message_gateway_channel(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS alert_push_delivery (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, alert_id BIGINT NOT NULL, owner_id BIGINT NOT NULL, priority VARCHAR(2) NOT NULL,
 channel_id VARCHAR(36) NOT NULL, provider VARCHAR(12) NOT NULL, recipient VARCHAR(200) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL, generation BIGINT NOT NULL,
 content VARCHAR(650) NOT NULL, state VARCHAR(12) NOT NULL, reason VARCHAR(160) NOT NULL, updated_at DATETIME(6) NOT NULL,
 created_at DATETIME(6) NOT NULL, next_attempt_at DATETIME(6) NOT NULL,
 UNIQUE KEY uq_alert_push_event(alert_id,channel_id,recipient), KEY ix_alert_dispatch(state,priority,id), KEY ix_alert_receipts(owner_id,id),
 CONSTRAINT fk_alert_push_owner FOREIGN KEY(owner_id) REFERENCES sys_user(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
