-- ============================================================
-- 036: sys_user.email 加唯一索引（应用层查重的兜底）
--
-- 注册与管理员改资料都是「先查后写」，并发下存在极小窗口造成一个邮箱
-- 绑到两个账号；一旦发生，这个邮箱的找回密码会因「按邮箱定位到多个账号」
-- 而被拒绝，两个账号都找不回密码。唯一索引把窗口交给数据库关死。
--
-- utf8mb4 默认排序规则不区分大小写，与应用层 IgnoreCase 查重同口径；
-- MySQL 唯一索引允许多个 NULL，未绑定邮箱的账号互不影响。
--
-- 幂等：information_schema 判断索引是否已存在。
-- 注意：若库里已存在重复邮箱（历史竞态产生），本脚本会建索引失败 ——
-- 先手工确认保留哪个账号的绑定、清掉其余行的 email（置 NULL），再重跑。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

SET @idx_exists := (
  SELECT COUNT(DISTINCT INDEX_NAME) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'sys_user'
    AND INDEX_NAME = 'uk_sys_user_email'
);
SET @ddl := IF(@idx_exists = 0,
  'ALTER TABLE sys_user ADD UNIQUE KEY uk_sys_user_email (email)',
  'SELECT ''uk_sys_user_email 已存在，跳过'' AS msg');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 校验
-- SHOW INDEX FROM sys_user WHERE Key_name = 'uk_sys_user_email';
