-- ============================================================
-- 081：文件备注
--
-- 背景：文件管理页给常用路径写一句备注（「这是 nginx 主配置」这类），
-- 备注按主机共享：同一台机器上任何有文件权限的人看到的都是同一份，
-- 最后修改人记在 updated_by。
--
-- 唯一键用 path 前缀：path 是 VARCHAR(1024)，utf8mb4 下整列索引 4096 字节，
-- 超过 InnoDB 3072 字节上限；取前 700 字符（2800 字节）加 host_id（8 字节）
-- 共 2808 字节，足够区分实际路径。
--
-- 幂等：表已存在则跳过
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS file_remark (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '记录 ID',
  host_id BIGINT NOT NULL COMMENT '所属主机',
  path VARCHAR(1024) NOT NULL COMMENT '目标机上的绝对路径',
  remark VARCHAR(255) NOT NULL COMMENT '备注内容',
  updated_by VARCHAR(64) DEFAULT NULL COMMENT '最后修改人',
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '最后修改时间',
  PRIMARY KEY (id),
  UNIQUE KEY uk_file_remark_path (host_id, path(700))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='文件备注（按主机共享）';

-- 校验：
-- SELECT id, host_id, path, remark, updated_by, updated_at FROM file_remark ORDER BY id DESC LIMIT 20;
