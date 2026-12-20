-- ============================================================
-- 083：脚本库补分组与「内置脚本」标记
--
-- 背景：脚本库支持分组筛选，并内置一批常用只读脚本。
-- 内置脚本是全平台共享的基线，任何人都不该改或删（改坏了所有人的定时任务
-- 会跟着变），所以用 is_system 标记，服务层据此拒绝改删。
--
-- 幂等：列已存在则跳过
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS aiops_add_script_library_group;
DELIMITER $$
CREATE PROCEDURE aiops_add_script_library_group()
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'script_library'
                   AND COLUMN_NAME = 'group_name') THEN
    ALTER TABLE script_library ADD COLUMN group_name VARCHAR(64) NULL COMMENT '分组名' AFTER description;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'script_library'
                   AND COLUMN_NAME = 'is_system') THEN
    ALTER TABLE script_library ADD COLUMN is_system TINYINT NOT NULL DEFAULT 0 COMMENT '1=内置脚本，不可改删' AFTER group_name;
  END IF;
END$$
DELIMITER ;

CALL aiops_add_script_library_group();
DROP PROCEDURE IF EXISTS aiops_add_script_library_group;

-- ============================================================
-- 校验
-- ============================================================
SELECT IF(
  (SELECT COUNT(*) FROM information_schema.COLUMNS
   WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'script_library'
     AND COLUMN_NAME IN ('group_name', 'is_system')) = 2,
  '083 OK：script_library 已补齐分组与内置标记',
  '083 失败：script_library 字段不完整') AS result;
