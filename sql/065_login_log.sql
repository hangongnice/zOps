-- 065：登录日志
-- 记录每次登录尝试（成功与失败），用于审计与暴力破解排查。
-- 只存用户名与来源地址，不存口令或令牌。
CREATE TABLE IF NOT EXISTS login_log (
  id BIGINT NOT NULL AUTO_INCREMENT,
  username VARCHAR(64) NOT NULL,
  ip VARCHAR(64) DEFAULT NULL,
  success TINYINT NOT NULL,
  reason VARCHAR(64) DEFAULT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_login_log_created (created_at),
  KEY idx_login_log_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
