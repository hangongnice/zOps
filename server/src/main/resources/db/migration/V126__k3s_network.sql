SET @net_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='k3s_install_job' AND column_name='network_version'), 'SELECT 1', 'ALTER TABLE k3s_install_job ADD COLUMN network_version INT NULL');
PREPARE net_stmt FROM @net_ddl;
EXECUTE net_stmt;
DEALLOCATE PREPARE net_stmt;

SET @net_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='k3s_install_job' AND column_name='network_mode'), 'SELECT 1', 'ALTER TABLE k3s_install_job ADD COLUMN network_mode VARCHAR(16) NULL');
PREPARE net_stmt FROM @net_ddl;
EXECUTE net_stmt;
DEALLOCATE PREPARE net_stmt;

SET @net_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='k3s_install_job' AND column_name='join_endpoint'), 'SELECT 1', 'ALTER TABLE k3s_install_job ADD COLUMN join_endpoint VARCHAR(128) NULL');
PREPARE net_stmt FROM @net_ddl;
EXECUTE net_stmt;
DEALLOCATE PREPARE net_stmt;

SET @net_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='k3s_install_job' AND column_name='tls_sans'), 'SELECT 1', 'ALTER TABLE k3s_install_job ADD COLUMN tls_sans VARCHAR(128) NULL');
PREPARE net_stmt FROM @net_ddl;
EXECUTE net_stmt;
DEALLOCATE PREPARE net_stmt;

SET @net_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='k3s_install_node' AND column_name='interface_name'), 'SELECT 1', 'ALTER TABLE k3s_install_node ADD COLUMN interface_name VARCHAR(15) NULL');
PREPARE net_stmt FROM @net_ddl;
EXECUTE net_stmt;
DEALLOCATE PREPARE net_stmt;

SET @net_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='k3s_install_node' AND column_name='external_address'), 'SELECT 1', 'ALTER TABLE k3s_install_node ADD COLUMN external_address VARCHAR(45) NULL');
PREPARE net_stmt FROM @net_ddl;
EXECUTE net_stmt;
DEALLOCATE PREPARE net_stmt;

SET @net_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='k3s_install_node' AND column_name='external_source'), 'SELECT 1', 'ALTER TABLE k3s_install_node ADD COLUMN external_source VARCHAR(20) NULL');
PREPARE net_stmt FROM @net_ddl;
EXECUTE net_stmt;
DEALLOCATE PREPARE net_stmt;

SET @net_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='k3s_install_node' AND column_name='network_state'), 'SELECT 1', 'ALTER TABLE k3s_install_node ADD COLUMN network_state VARCHAR(24) NULL');
PREPARE net_stmt FROM @net_ddl;
EXECUTE net_stmt;
DEALLOCATE PREPARE net_stmt;

SET @net_ddl = IF(EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='k3s_install_node' AND index_name='uq_k3s_external_ip'), 'SELECT 1', 'ALTER TABLE k3s_install_node ADD UNIQUE KEY uq_k3s_external_ip(job_id,external_address)');
PREPARE net_stmt FROM @net_ddl;
EXECUTE net_stmt;
DEALLOCATE PREPARE net_stmt;
