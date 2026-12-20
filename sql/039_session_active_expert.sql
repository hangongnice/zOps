-- 039: 会话记录当前接管的专家。可重复执行。
-- 召唤专家后由这位专家直接对话（人格 = 名片提示词），刷新页面仍然保持；
-- 清除召唤时置空，回到默认人格。
USE aiops;
SET NAMES utf8mb4;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
               WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='agent_session'
                 AND COLUMN_NAME='active_expert_key')=0,
  'ALTER TABLE agent_session ADD COLUMN active_expert_key VARCHAR(64) NULL', 'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
