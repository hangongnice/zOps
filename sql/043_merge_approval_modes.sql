-- 043: 合并审批模式 —— acceptEdits / bypassPermissions 与 default 的行为完全相同
--
-- 依据：PermissionMode.decide 在部署模式下把普通写一律放行，危险档在
-- default / acceptEdits / bypassPermissions 三档都返回 ASK；排查模式下写操作
-- 在 CommandGuard 层就被硬拒。也就是说这三档在所有场景下无可观测差异，
-- 继续展示只会让用户以为选了有区别。
--
-- 产品对外只保留四档：default / plan / dontAsk / auto。
-- 旧值统一归一为 default —— 迁移前后用户的实际行为完全不变。
-- 可重复执行。

USE aiops;
SET NAMES utf8mb4;

-- ① 全局审批模式
UPDATE sys_config
   SET config_value = 'default'
 WHERE config_key = 'agent.approval_mode'
   AND config_value IN ('acceptEdits', 'bypassPermissions');

-- ② 每个用户自己的审批模式（键形如 agent.user.<id>.approval_mode）
UPDATE sys_config
   SET config_value = 'default'
 WHERE config_key LIKE 'agent.user.%.approval_mode'
   AND config_value IN ('acceptEdits', 'bypassPermissions');

-- ③ 管理员给用户设的执行模式天花板
UPDATE sys_user
   SET max_permission_mode = 'default'
 WHERE max_permission_mode = 'acceptEdits';

UPDATE sys_user
   SET max_permission_mode = 'auto'
 WHERE max_permission_mode = 'bypassPermissions';

-- ④ 新用户默认上限改为当前最高可用档（bypassPermissions 已不存在）
ALTER TABLE sys_user
  MODIFY COLUMN max_permission_mode VARCHAR(24) NOT NULL DEFAULT 'auto'
  COMMENT '执行模式天花板；默认不限制，管理员按需收紧';
