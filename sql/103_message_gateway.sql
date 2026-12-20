-- 每个账号独立的私聊渠道与有序回件。消息正文、模型回复和渠道密钥均由应用加密。
USE aiops;
CREATE TABLE IF NOT EXISTS message_gateway_channel (
  id VARCHAR(36) NOT NULL PRIMARY KEY, owner_id BIGINT NOT NULL, provider VARCHAR(12) NOT NULL,
  app_id VARCHAR(255) NOT NULL DEFAULT '', app_slot VARCHAR(64) UNIQUE, secret_data TEXT, verification_data TEXT, encrypt_key_data TEXT,
  allowed_sender TEXT NOT NULL, enabled BOOLEAN NOT NULL DEFAULT FALSE, generation BIGINT NOT NULL DEFAULT 0,
  poll_cursor MEDIUMTEXT, status VARCHAR(255) NOT NULL,
  UNIQUE KEY uq_message_gateway_owner (owner_id,provider),
  CONSTRAINT fk_gateway_owner FOREIGN KEY (owner_id) REFERENCES sys_user(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS message_gateway_message (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, channel_id VARCHAR(36) NOT NULL, event_key VARCHAR(64) NOT NULL,
  generation BIGINT NOT NULL, inbound_id VARCHAR(255) NOT NULL, sender VARCHAR(255) NOT NULL, thread_id VARCHAR(255) NOT NULL,
  reply_context TEXT, text_data TEXT NOT NULL, answer_data TEXT, state VARCHAR(16) NOT NULL, created_ms BIGINT NOT NULL, updated_ms BIGINT NOT NULL,
  UNIQUE KEY uq_gateway_event (channel_id,event_key), KEY ix_gateway_queue (state,id),
  KEY ix_gateway_channel_history (channel_id,generation,id), KEY ix_gateway_recent (channel_id,created_ms),
  CONSTRAINT fk_gateway_channel FOREIGN KEY (channel_id) REFERENCES message_gateway_channel(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
