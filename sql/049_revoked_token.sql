-- 已退出的登录令牌只保存 SHA-256 摘要，过期后可清理。可重复执行。
USE aiops;
SET NAMES utf8mb4;
CREATE TABLE IF NOT EXISTS revoked_token (
  token_hash CHAR(64) NOT NULL PRIMARY KEY,
  expires_at DATETIME(6) NOT NULL,
  KEY idx_revoked_token_expires (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
