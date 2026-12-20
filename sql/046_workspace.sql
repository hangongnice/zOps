-- 046: 工作区——把对话按业务线/环境分开
--
-- 之前所有会话堆在一个列表里，生产排障和测试调试混在一起。
-- 工作区提供一个轻量分组：每个账号可以有多个工作区，切换后只看该工作区的会话。
--
-- 说明：这是「会话分组」，不是多租户隔离 —— 主机、资源对象仍然是账号级共享。
-- 数据隔离要另做一套，不在本次范围内。
-- 可重复执行。

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS workspace (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(64) NOT NULL,
  owner_id BIGINT NOT NULL,
  created_at DATETIME(6) NOT NULL,
  updated_at DATETIME(6) NOT NULL,
  UNIQUE KEY uk_workspace_owner_name (owner_id, name),
  INDEX idx_workspace_owner (owner_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 会话归属的工作区；NULL 表示「未分组」（升级前的历史会话都在这里）
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
               WHERE TABLE_SCHEMA = DATABASE()
                 AND TABLE_NAME = 'agent_session'
                 AND COLUMN_NAME = 'workspace_id') = 0,
  'ALTER TABLE agent_session ADD COLUMN workspace_id BIGINT NULL COMMENT ''所属工作区；NULL 表示未分组'' AFTER group_id',
  'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @idx = IF((SELECT COUNT(*) FROM information_schema.STATISTICS
               WHERE TABLE_SCHEMA = DATABASE()
                 AND TABLE_NAME = 'agent_session'
                 AND INDEX_NAME = 'idx_session_workspace') = 0,
  'ALTER TABLE agent_session ADD INDEX idx_session_workspace (workspace_id)',
  'SELECT 1');
PREPARE stmt2 FROM @idx; EXECUTE stmt2; DEALLOCATE PREPARE stmt2;
