-- ====================================================================
-- 012: 平台免费模型的每日用量（2026-10-18）
--
-- 背景：管理员配置一份「平台免费模型」给没有自己 API Key 的普通用户使用，
-- 需要按「用户 + 日期」记录每天的请求数和 token 数，用于额度与速率限制。
-- 不改动任何现有表。
--
-- 幂等：CREATE TABLE IF NOT EXISTS + 唯一键重名判断，重复执行无副作用。
-- ====================================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS user_llm_usage (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  usage_date DATE NOT NULL,
  requests INT NOT NULL DEFAULT 0,
  tokens BIGINT NOT NULL DEFAULT 0,
  updated_at DATETIME(3) NOT NULL,
  UNIQUE KEY uk_user_llm_usage_day (user_id, usage_date),
  KEY idx_user_llm_usage_date (usage_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 校验：应能看到表结构
-- SHOW CREATE TABLE user_llm_usage;
