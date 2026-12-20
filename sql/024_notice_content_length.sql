-- ============================================================
-- 024: 公告改为富文本
--
-- 正文存 HTML（支持加粗、颜色、内嵌图片），字段扩到 MEDIUMTEXT。
-- 幂等：重复执行无副作用。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

ALTER TABLE notification
  MODIFY COLUMN content MEDIUMTEXT NULL COMMENT '正文（富文本 HTML）';

-- 校验
-- SHOW COLUMNS FROM notification LIKE 'content';
