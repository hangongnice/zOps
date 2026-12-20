-- ============================================================
-- 076: 文件共享登记表（SMB / WebDAV / FTP）（2026-11-13）
--
-- 背景：文件共享的「配置」在目标机上（smb.conf 的托管区块、WebDAV 的
-- systemd unit），本表只登记「哪些共享项是平台建的」，是删除与重建托管
-- 配置的唯一依据。所以：
--   · kind 只存平台能管的三类：SMB / WEBDAV / FTP
--   · FTP 目前只展示现有账号，不写任何记录（表结构保留 account 列）
--   · 平台只改自己登记过的共享，主机自带的共享只读展示
--
-- 幂等：表已存在则跳过
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS file_share (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '共享项 ID',
  host_id BIGINT NOT NULL COMMENT '目标主机',
  kind VARCHAR(16) NOT NULL COMMENT 'SMB / WEBDAV / FTP',
  name VARCHAR(64) NOT NULL COMMENT '共享名（SMB 的 [name]）',
  path VARCHAR(512) NULL COMMENT '共享目录（绝对路径）',
  readonly TINYINT(1) NOT NULL DEFAULT 1 COMMENT '1=只读 0=可写',
  account VARCHAR(64) NULL COMMENT '允许访问的账号（SMB 的 valid users）',
  created_by VARCHAR(64) NOT NULL COMMENT '创建人账号',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_file_share_host_kind_name (host_id, kind, name),
  KEY idx_file_share_host (host_id, kind)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='平台托管的文件共享项';

-- 校验：
-- SELECT id, host_id, kind, name, path, readonly, account FROM file_share ORDER BY id DESC LIMIT 20;
