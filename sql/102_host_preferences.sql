-- NULL 保留原有账号或运维组通用偏好；不从旧文本猜测主机归属。
USE aiops;
SET @stmt = IF(EXISTS(SELECT 1 FROM information_schema.columns
    WHERE table_schema=DATABASE() AND table_name='user_memory' AND column_name='host_id'),
    'SELECT 1', 'ALTER TABLE user_memory ADD COLUMN host_id BIGINT NULL');
PREPARE add_host_scope FROM @stmt;
EXECUTE add_host_scope;
DEALLOCATE PREPARE add_host_scope;
