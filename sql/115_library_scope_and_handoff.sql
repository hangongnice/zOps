-- 115：脚本和编排模板的私有/团队范围，以及离组交接责任记录。
SET @ddl=IF(NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='script_library' AND column_name='owner_id'), 'ALTER TABLE script_library ADD COLUMN owner_id BIGINT NULL', 'SELECT 1');
PREPARE library_ddl FROM @ddl; EXECUTE library_ddl; DEALLOCATE PREPARE library_ddl;
SET @ddl=IF(NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='script_library' AND column_name='team_id'), 'ALTER TABLE script_library ADD COLUMN team_id BIGINT NULL', 'SELECT 1');
PREPARE library_ddl FROM @ddl; EXECUTE library_ddl; DEALLOCATE PREPARE library_ddl;
UPDATE script_library s LEFT JOIN sys_user u ON BINARY u.username=BINARY s.created_by SET s.owner_id=COALESCE(u.id,0) WHERE s.owner_id IS NULL AND s.is_system=0;
SET @ddl=IF(NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='script_library' AND column_name='name_scope'), 'ALTER TABLE script_library ADD COLUMN name_scope VARCHAR(32) GENERATED ALWAYS AS (CASE WHEN is_system=1 THEN ''builtin'' WHEN team_id IS NOT NULL THEN CONCAT(''t:'',team_id) ELSE CONCAT(''u:'',COALESCE(owner_id,0)) END) STORED', 'SELECT 1');
PREPARE library_ddl FROM @ddl; EXECUTE library_ddl; DEALLOCATE PREPARE library_ddl;
SET @ddl=IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='script_library' AND index_name='uq_script_library_scope_name'), 'ALTER TABLE script_library ADD UNIQUE INDEX uq_script_library_scope_name(name_scope,name)', 'SELECT 1');
PREPARE library_ddl FROM @ddl; EXECUTE library_ddl; DEALLOCATE PREPARE library_ddl;
SET @ddl=IF(EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='script_library' AND index_name='uk_script_library_name'), 'ALTER TABLE script_library DROP INDEX uk_script_library_name', 'SELECT 1');
PREPARE library_ddl FROM @ddl; EXECUTE library_ddl; DEALLOCATE PREPARE library_ddl;

SET @ddl=IF(NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='compose_template' AND column_name='owner_id'), 'ALTER TABLE compose_template ADD COLUMN owner_id BIGINT NULL', 'SELECT 1');
PREPARE library_ddl FROM @ddl; EXECUTE library_ddl; DEALLOCATE PREPARE library_ddl;
SET @ddl=IF(NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='compose_template' AND column_name='team_id'), 'ALTER TABLE compose_template ADD COLUMN team_id BIGINT NULL', 'SELECT 1');
PREPARE library_ddl FROM @ddl; EXECUTE library_ddl; DEALLOCATE PREPARE library_ddl;
UPDATE compose_template s LEFT JOIN sys_user u ON BINARY u.username=BINARY s.created_by SET s.owner_id=COALESCE(u.id,0) WHERE s.owner_id IS NULL;
SET @ddl=IF(NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='compose_template' AND column_name='name_scope'), 'ALTER TABLE compose_template ADD COLUMN name_scope VARCHAR(32) GENERATED ALWAYS AS (CASE WHEN team_id IS NOT NULL THEN CONCAT(''t:'',team_id) ELSE CONCAT(''u:'',COALESCE(owner_id,0)) END) STORED', 'SELECT 1');
PREPARE library_ddl FROM @ddl; EXECUTE library_ddl; DEALLOCATE PREPARE library_ddl;
SET @ddl=IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='compose_template' AND index_name='uq_compose_template_scope_name'), 'ALTER TABLE compose_template ADD UNIQUE INDEX uq_compose_template_scope_name(name_scope,name)', 'SELECT 1');
PREPARE library_ddl FROM @ddl; EXECUTE library_ddl; DEALLOCATE PREPARE library_ddl;
SET @ddl=IF(EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='compose_template' AND index_name='uk_compose_template_name'), 'ALTER TABLE compose_template DROP INDEX uk_compose_template_name', 'SELECT 1');
PREPARE library_ddl FROM @ddl; EXECUTE library_ddl; DEALLOCATE PREPARE library_ddl;

CREATE TABLE IF NOT EXISTS team_handoff_change (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  handoff_id BIGINT NOT NULL, old_recipient_id BIGINT NOT NULL, old_recipient_name VARCHAR(64) NOT NULL,
  old_status VARCHAR(16) NOT NULL, old_accepted_at DATETIME(3) NULL,
  new_recipient_id BIGINT NULL, new_recipient_name VARCHAR(64) NULL, operator_id BIGINT NULL,
  changed_at DATETIME(3) NOT NULL,
  KEY idx_handoff_change_history (handoff_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 已离组的旧接手人无法处理原单。一次事务保留原责任记录并关闭对应待办。
START TRANSACTION;
INSERT INTO team_handoff_change(handoff_id,old_recipient_id,old_recipient_name,old_status,old_accepted_at,changed_at)
SELECT h.id,h.recipient_id,h.recipient_name,h.status,h.accepted_at,NOW(3)
FROM team_handoff h
WHERE h.status IN ('PENDING','ACCEPTED') AND NOT EXISTS (
  SELECT 1 FROM team_member m WHERE m.team_id=h.team_id AND m.user_id=h.recipient_id
);
UPDATE team_handoff h JOIN team_handoff_change c ON c.handoff_id=h.id AND c.operator_id IS NULL AND c.new_recipient_id IS NULL
SET h.status='CLOSED' WHERE h.status IN ('PENDING','ACCEPTED');
COMMIT;
