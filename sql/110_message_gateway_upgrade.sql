-- 消息网关升级：长连接模式、Home Channel 订阅事件、IM 线程绑定与多模态载荷。
USE aiops;

SET @stmt = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='message_gateway_channel' AND column_name='transport_mode'),
  'SELECT 1', 'ALTER TABLE message_gateway_channel ADD COLUMN transport_mode VARCHAR(16) NOT NULL DEFAULT ''webhook''');
PREPARE gw_alter FROM @stmt; EXECUTE gw_alter; DEALLOCATE PREPARE gw_alter;

SET @stmt = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='message_gateway_channel' AND column_name='notify_events'),
  'SELECT 1', 'ALTER TABLE message_gateway_channel ADD COLUMN notify_events VARCHAR(64) NOT NULL DEFAULT ''alert''');
PREPARE gw_alter FROM @stmt; EXECUTE gw_alter; DEALLOCATE PREPARE gw_alter;

SET @stmt = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='message_gateway_message' AND column_name='media_json'),
  'SELECT 1', 'ALTER TABLE message_gateway_message ADD COLUMN media_json MEDIUMTEXT NULL');
PREPARE gw_alter FROM @stmt; EXECUTE gw_alter; DEALLOCATE PREPARE gw_alter;

SET @stmt = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='message_gateway_message' AND column_name='urgent'),
  'SELECT 1', 'ALTER TABLE message_gateway_message ADD COLUMN urgent BOOLEAN NOT NULL DEFAULT FALSE');
PREPARE gw_alter FROM @stmt; EXECUTE gw_alter; DEALLOCATE PREPARE gw_alter;

CREATE TABLE IF NOT EXISTS message_gateway_thread (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  channel_id VARCHAR(36) NOT NULL,
  generation BIGINT NOT NULL,
  sender VARCHAR(255) NOT NULL,
  thread_id VARCHAR(255) NOT NULL,
  agent_session_id BIGINT NULL,
  host_id BIGINT NULL,
  group_id BIGINT NULL,
  task_mode VARCHAR(16) NOT NULL DEFAULT 'DIAGNOSE',
  last_alert_id BIGINT NULL,
  last_alert_host_id BIGINT NULL,
  last_alert_summary TEXT NULL,
  last_alert_ms BIGINT NOT NULL DEFAULT 0,
  updated_ms BIGINT NOT NULL,
  UNIQUE KEY uq_gw_thread (channel_id, generation, sender, thread_id),
  KEY ix_gw_thread_session (agent_session_id),
  CONSTRAINT fk_gw_thread_channel FOREIGN KEY (channel_id) REFERENCES message_gateway_channel(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
