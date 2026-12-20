-- ============================================================
-- 079: 登录日志补 UA 与设备信息
--
-- 背景：日志审计的「访问日志」页需要展示「登录 IP / 登录地址 /
-- 用户代理 / 登录状态 / 时间」。以前只记了 IP 和结果，出问题时看不出
-- 「是本人从常用浏览器登录的」还是「有人拿脚本在撞库」。
--
-- user_agent 保留原始串（截断到 255），ua_name 是解析后的可读名（如
-- "Chrome 141 / Windows"），解析放在应用侧做，库里只存结果。
--
-- 归属地（IP → 省市）**不存库**：需要离线 IP 库，属于后续能力；
-- 这一列先留着，届时由解析结果回填，不改变现有接口形状。
--
-- 幂等：列已存在则跳过（用 information_schema 判断，重复执行不报错）。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS aiops_add_login_log_ua;
DELIMITER $$
CREATE PROCEDURE aiops_add_login_log_ua()
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'login_log'
                   AND COLUMN_NAME = 'user_agent') THEN
    ALTER TABLE login_log ADD COLUMN user_agent VARCHAR(255) NULL COMMENT '原始 UA 串' AFTER ip;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'login_log'
                   AND COLUMN_NAME = 'ua_name') THEN
    ALTER TABLE login_log ADD COLUMN ua_name VARCHAR(64) NULL COMMENT '解析后的设备/浏览器名' AFTER user_agent;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'login_log'
                   AND COLUMN_NAME = 'address') THEN
    ALTER TABLE login_log ADD COLUMN address VARCHAR(64) NULL COMMENT 'IP 归属地（预留，暂为空）' AFTER ua_name;
  END IF;
END$$
DELIMITER ;

CALL aiops_add_login_log_ua();
DROP PROCEDURE IF EXISTS aiops_add_login_log_ua;

-- 按时间倒序分页是这一页的主要查询，已有 idx_login_log_created；
-- 按用户名 + 时间查「某个人的登录历史」需要联合索引。
DROP PROCEDURE IF EXISTS aiops_add_login_log_user_time;
DELIMITER $$
CREATE PROCEDURE aiops_add_login_log_user_time()
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.STATISTICS
                 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'login_log'
                   AND INDEX_NAME = 'idx_login_log_user_time') THEN
    ALTER TABLE login_log ADD KEY idx_login_log_user_time (username, created_at);
  END IF;
END$$
DELIMITER ;

CALL aiops_add_login_log_user_time();
DROP PROCEDURE IF EXISTS aiops_add_login_log_user_time;

-- ============================================================
-- 校验
-- ============================================================
SELECT IF(
  (SELECT COUNT(*) FROM information_schema.COLUMNS
   WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'login_log'
     AND COLUMN_NAME IN ('user_agent', 'ua_name', 'address')) = 3,
  '079 OK：login_log 已补齐 UA / 归属地字段',
  '079 失败：login_log 字段不完整') AS result;
