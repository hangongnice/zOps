-- ============================================================
-- 082：文件收藏夹
--
-- 背景：文件管理页把常去的目录收藏起来，按账号隔离：每个人只看自己的收藏，
-- 同一台主机上不同账号互不影响。
--
-- 唯一键用 path 前缀：username(64) + host_id(8) + path(700) 共 3064 字节，
-- 低于 InnoDB 3072 字节上限；path 整列索引（4096 字节）会建不出来。
--
-- 幂等：表已存在则跳过
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS file_favorite (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '记录 ID',
  username VARCHAR(64) NOT NULL COMMENT '收藏人（按账号隔离）',
  host_id BIGINT NOT NULL COMMENT '所属主机',
  path VARCHAR(1024) NOT NULL COMMENT '目标机上的绝对路径',
  name VARCHAR(255) NOT NULL COMMENT '展示名称',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '收藏时间',
  PRIMARY KEY (id),
  UNIQUE KEY uk_file_favorite_path (username, host_id, path(700)),
  KEY idx_file_favorite_user (username, host_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='文件收藏夹（按账号隔离）';

-- 校验：
-- SELECT id, username, host_id, path, name, created_at FROM file_favorite ORDER BY id DESC LIMIT 20;
