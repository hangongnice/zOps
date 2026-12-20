-- ============================================================
-- 084：定时任务补分组
--
-- 背景：计划任务页支持按分组筛选与批量设置分组。
-- 分组只按名字存在（输入或选已有），不单独建分组表 —— 任务量不大，
-- 独立分组表带来的重命名/删除级联不值得。
--
-- 幂等：列已存在则跳过
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS aiops_add_scheduled_task_group;
DELIMITER $$
CREATE PROCEDURE aiops_add_scheduled_task_group()
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'scheduled_task'
                   AND COLUMN_NAME = 'group_name') THEN
    ALTER TABLE scheduled_task ADD COLUMN group_name VARCHAR(64) NULL COMMENT '分组名' AFTER name;
  END IF;
END$$
DELIMITER ;

CALL aiops_add_scheduled_task_group();
DROP PROCEDURE IF EXISTS aiops_add_scheduled_task_group;

-- ============================================================
-- 校验
-- ============================================================
SELECT IF(
  (SELECT COUNT(*) FROM information_schema.COLUMNS
   WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'scheduled_task'
     AND COLUMN_NAME = 'group_name') = 1,
  '084 OK：scheduled_task 已补充分组',
  '084 失败：scheduled_task 缺少 group_name') AS result;
