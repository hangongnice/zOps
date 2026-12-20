-- ============================================================
-- 077: 网站（nginx）托管站点的平台侧记录
--
-- 只记「平台建了哪些站点、它们该长什么样」。站点是否真的存在、是否启用，
-- 一律以目标机上的文件为准：
--   /etc/nginx/conf.d/aiops-{name}.conf           启用
--   /etc/nginx/conf.d/aiops-{name}.conf.disabled  停用
-- 文件被手工删掉时，本表不会让站点复活；列表接口按目标机实际文件合并显示。
--
-- 幂等：表已存在则跳过。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS website (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '站点 ID',
  host_id BIGINT NOT NULL COMMENT '所属主机',
  name VARCHAR(64) NOT NULL COMMENT '站点名（配置文件 aiops-{name}.conf）',
  domains VARCHAR(255) NOT NULL COMMENT '域名，逗号分隔',
  type VARCHAR(16) NOT NULL DEFAULT 'static' COMMENT 'static 静态站点 / proxy 反向代理',
  root_path VARCHAR(255) NULL COMMENT '静态站点根目录（反代为 NULL）',
  upstream VARCHAR(128) NULL COMMENT '反代上游 host:port（静态为 NULL）',
  port INT NOT NULL DEFAULT 80 COMMENT '监听端口',
  ssl_enabled TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否已切到 HTTPS（自签证书）',
  created_by VARCHAR(64) NULL COMMENT '创建人账号',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (id),
  UNIQUE KEY uk_website_host_name (host_id, name),
  KEY idx_website_host (host_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='平台托管的 nginx 站点';

-- 校验：
-- SELECT id, host_id, name, domains, type, port, ssl_enabled FROM website ORDER BY id DESC LIMIT 20;
