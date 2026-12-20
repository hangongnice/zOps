CREATE TABLE IF NOT EXISTS schedule_run (
  id VARCHAR(36) NOT NULL PRIMARY KEY,
  task_id BIGINT NOT NULL,
  started_at DATETIME(3) NOT NULL,
  finished_at DATETIME(3) NULL,
  trigger_type VARCHAR(12) NOT NULL,
  state VARCHAR(12) NOT NULL,
  result TEXT,
  INDEX idx_schedule_run_history(task_id,started_at,id),
  INDEX idx_schedule_run_state(state,started_at),
  INDEX idx_schedule_run_cleanup(finished_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

SET @run_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
    WHERE table_schema=DATABASE() AND table_name='batch_host_result' AND column_name='run_state'),
    'SELECT 1','ALTER TABLE batch_host_result ADD COLUMN run_state VARCHAR(12) NULL');
PREPARE run_stmt FROM @run_ddl;
EXECUTE run_stmt;
DEALLOCATE PREPARE run_stmt;

SET @run_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
    WHERE table_schema=DATABASE() AND table_name='scheduled_task' AND column_name='active_run_id'),
    'SELECT 1','ALTER TABLE scheduled_task ADD COLUMN active_run_id VARCHAR(36) NULL');
PREPARE run_stmt FROM @run_ddl;
EXECUTE run_stmt;
DEALLOCATE PREPARE run_stmt;
