-- ============================================================
-- 054: 分片上传会话与对话附件（2026-11-03）
--
-- 背景：对话附件要支持 1GB、文件管理要支持 5GB，单请求 multipart
--       会把整个文件读进内存，必须改为分片落盘后合并。
--       对话附件还需要保存解析出的纯文本，供 AI 按需读取。
--
-- 幂等：两张表都用 IF NOT EXISTS，重复执行不报错。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS upload_session (
  id              VARCHAR(36)   NOT NULL,
  owner_id        BIGINT        NOT NULL,
  purpose         VARCHAR(24)   NOT NULL COMMENT 'ATTACHMENT / FILE_TRANSFER',
  file_name       VARCHAR(200)  NOT NULL,
  file_size       BIGINT        NOT NULL,
  chunk_size      BIGINT        NOT NULL,
  total_chunks    INT           NOT NULL,
  received_bitmap VARCHAR(8000) NOT NULL DEFAULT '' COMMENT '已收分片序号，逗号分隔',
  target_host_id  BIGINT        NULL,
  remote_path     VARCHAR(1024) NULL,
  status          VARCHAR(16)   NOT NULL DEFAULT 'UPLOADING',
  created_at      DATETIME(3)   NOT NULL,
  updated_at      DATETIME(3)   NOT NULL,
  expires_at      DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  KEY idx_upload_owner (owner_id, status),
  KEY idx_upload_expire (status, expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS agent_attachment (
  id               BIGINT        NOT NULL AUTO_INCREMENT,
  owner_id         BIGINT        NOT NULL,
  session_id       BIGINT        NULL,
  file_name        VARCHAR(200)  NOT NULL,
  content_type     VARCHAR(64)   NOT NULL,
  size             BIGINT        NOT NULL,
  sha256           VARCHAR(64)   NULL,
  stored_path      VARCHAR(1024) NOT NULL,
  extracted_path   VARCHAR(1024) NULL,
  page_index_path  VARCHAR(1024) NULL,
  char_count       BIGINT        NOT NULL DEFAULT 0,
  page_count       INT           NOT NULL DEFAULT 0,
  parse_status     VARCHAR(16)   NOT NULL,
  created_at       DATETIME(3)   NOT NULL,
  PRIMARY KEY (id),
  KEY idx_attachment_owner (owner_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
