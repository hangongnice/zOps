-- 保留原路径前缀长度，在同一条原子 DDL 内切换唯一键。先升级所有读取端。
SET @iso_old = (SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='vm_iso' AND index_name='uk_vm_iso_path');
SET @iso_new = (SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='vm_iso' AND index_name='uk_vm_iso_host_path');
SET @iso_ddl = CASE
 WHEN @iso_old > 0 AND @iso_new = 0 THEN 'ALTER TABLE vm_iso ADD UNIQUE KEY uk_vm_iso_host_path(host_id, path(700)), DROP INDEX uk_vm_iso_path'
 WHEN @iso_old = 0 AND @iso_new = 0 THEN 'ALTER TABLE vm_iso ADD UNIQUE KEY uk_vm_iso_host_path(host_id, path(700))'
 WHEN @iso_old > 0 THEN 'ALTER TABLE vm_iso DROP INDEX uk_vm_iso_path'
 ELSE 'SELECT 1' END;
PREPARE iso_migration FROM @iso_ddl;
EXECUTE iso_migration;
DEALLOCATE PREPARE iso_migration;
