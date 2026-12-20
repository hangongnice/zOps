-- 权限模式取值规范化迁移（2026-10-15）
--
-- 为什么需要这个脚本：模式值是以**枚举名字符串**存在 sys_config 里的。
-- 改名的代码上线后，旧值会被 PermissionMode.fromWire 认不出来 —— 读侧有兜底
-- （回落到 default 并打警告），服务不会崩，但**用户的设置会被悄悄改掉**。
-- 所以必须显式迁移，而不是指望兜底。
--
-- 幂等：每条都带 WHERE config_value = '<旧值>'，重复执行无副作用。

USE aiops;
SET NAMES utf8mb4;

UPDATE sys_config SET config_value = 'default'
  WHERE config_key = 'agent.approval_mode' AND config_value = 'READ_AUTO_WRITE_ASK';

UPDATE sys_config SET config_value = 'plan'
  WHERE config_key = 'agent.approval_mode' AND config_value = 'PLAN_ONLY';

UPDATE sys_config SET config_value = 'dontAsk'
  WHERE config_key = 'agent.approval_mode' AND config_value = 'DONT_ASK';

UPDATE sys_config SET config_value = 'bypassPermissions'
  WHERE config_key = 'agent.approval_mode' AND config_value = 'FULL_AUTO';

UPDATE sys_config SET config_value = 'auto'
  WHERE config_key = 'agent.approval_mode' AND config_value = 'AUTO_WITH_REVIEW';

-- 校验：迁移后不该再有旧值残留（正常情况下这条查询应返回空集）
-- SELECT config_key, config_value FROM sys_config
--   WHERE config_key = 'agent.approval_mode'
--     AND config_value IN ('READ_AUTO_WRITE_ASK','PLAN_ONLY','DONT_ASK',
--                          'FULL_AUTO','AUTO_WITH_REVIEW');