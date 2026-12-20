-- ============================================================
-- 051: 故障经验库私有化
--
-- 「脱敏共享」功能下线，故障经验只对本人可见；管理端「记忆库管理」同时下线。
--   1) 清理追溯不到主人的旧经验（owner_id 为空或为 0）：本次改动后它们既检索不到
--      也无人可管理，属于纯垃圾；
--   2) 删除 published 列：共享机制已下线，该列不再有任何意义。
--
-- ⚠️ 部署顺序：必须先发布新代码，再执行本脚本。
--    反序（旧代码 + 已删列）会让旧代码访问 published 列时报错。
-- 本脚本可重复执行。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

-- 无主经验（owner_id 为空）：先按会话归属回填，回填不到的再删
UPDATE fault_memory m
JOIN agent_session s ON s.id = m.source_session_id
JOIN sys_user u ON u.username = s.created_by
SET m.owner_id = u.id
WHERE m.owner_id IS NULL OR m.owner_id = 0;

DELETE FROM fault_memory WHERE owner_id IS NULL OR owner_id = 0;

-- 删除 published 列（列不存在时跳过）
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
               WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='fault_memory'
                 AND COLUMN_NAME='published')=0,
  'SELECT 1',
  'ALTER TABLE fault_memory DROP COLUMN published');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
