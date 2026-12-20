-- Global retention cleanup needs a time-leading index; keep idx_host_metric_time for host queries.
SET @metric_time_index_exists = (SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'host_metric' AND INDEX_NAME = 'idx_host_metric_cleanup_time');
SET @metric_time_index_ddl = IF(@metric_time_index_exists = 0,
    'ALTER TABLE host_metric ADD INDEX idx_host_metric_cleanup_time (collected_at)', 'SELECT 1');
PREPARE metric_time_index_stmt FROM @metric_time_index_ddl;
EXECUTE metric_time_index_stmt;
DEALLOCATE PREPARE metric_time_index_stmt;
