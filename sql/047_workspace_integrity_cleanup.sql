-- 047：清理旧版本遗留的不存在、跨账号或 0 工作区引用；保留会话正文。
-- 先执行 046，可重复执行。
USE aiops;
SET NAMES utf8mb4;
UPDATE agent_session s
LEFT JOIN workspace w ON w.id = s.workspace_id
LEFT JOIN sys_user u ON u.id = w.owner_id AND u.username = s.created_by
SET s.workspace_id = NULL
WHERE s.workspace_id IS NOT NULL AND (w.id IS NULL OR u.id IS NULL);
