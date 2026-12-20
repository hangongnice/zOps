-- 兼容先手工初始化再 Flyway；逐列幂等，不修改已有密码数据。
SET @host_auth_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='host' AND column_name='auth_type'), 'SELECT 1', 'ALTER TABLE host ADD COLUMN auth_type VARCHAR(16) NOT NULL DEFAULT ''PASSWORD''');
PREPARE host_auth_stmt FROM @host_auth_ddl;
EXECUTE host_auth_stmt;
DEALLOCATE PREPARE host_auth_stmt;

SET @host_auth_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='host' AND column_name='private_key_enc'), 'SELECT 1', 'ALTER TABLE host ADD COLUMN private_key_enc TEXT NULL');
PREPARE host_auth_stmt FROM @host_auth_ddl;
EXECUTE host_auth_stmt;
DEALLOCATE PREPARE host_auth_stmt;

SET @host_auth_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='host' AND column_name='passphrase_enc'), 'SELECT 1', 'ALTER TABLE host ADD COLUMN passphrase_enc TEXT NULL');
PREPARE host_auth_stmt FROM @host_auth_ddl;
EXECUTE host_auth_stmt;
DEALLOCATE PREPARE host_auth_stmt;

SET @host_auth_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='host' AND column_name='ssh_verified_at'), 'SELECT 1', 'ALTER TABLE host ADD COLUMN ssh_verified_at TIMESTAMP(6) NULL');
PREPARE host_auth_stmt FROM @host_auth_ddl;
EXECUTE host_auth_stmt;
DEALLOCATE PREPARE host_auth_stmt;

SET @host_auth_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='host' AND column_name='ssh_verified_config'), 'SELECT 1', 'ALTER TABLE host ADD COLUMN ssh_verified_config VARCHAR(64) NULL');
PREPARE host_auth_stmt FROM @host_auth_ddl;
EXECUTE host_auth_stmt;
DEALLOCATE PREPARE host_auth_stmt;

