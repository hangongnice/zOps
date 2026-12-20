-- Persist consecutive SSH probe failures across application restarts.
SET @probe_column = (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'host' AND COLUMN_NAME = 'probe_failures');
SET @probe_ddl = IF(@probe_column = 0,
    'ALTER TABLE host ADD COLUMN probe_failures INT NOT NULL DEFAULT 0', 'SELECT 1');
PREPARE probe_stmt FROM @probe_ddl;
EXECUTE probe_stmt;
DEALLOCATE PREPARE probe_stmt;
