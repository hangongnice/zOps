-- ============================================================
-- 033: 终端会话录像索引（传统堡垒机的「会话回放」）
--
-- 录像本体放在磁盘（JSONL：header + 输出事件 + 尺寸事件），
-- 这张表只存元数据，列表页只查库，点回放时再按 id 读文件。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS terminal_recording (
  id           BIGINT PRIMARY KEY AUTO_INCREMENT,
  session_id   VARCHAR(64)  NOT NULL COMMENT 'WebSocket 会话 id',
  username     VARCHAR(64)  NOT NULL COMMENT '操作者',
  host_id      BIGINT       NOT NULL COMMENT '目标主机 id',
  host_name    VARCHAR(128) NULL,
  client_ip    VARCHAR(64)  NULL COMMENT '来源 IP',
  started_at   DATETIME     NOT NULL,
  ended_at     DATETIME     NULL,
  duration_ms  BIGINT       NOT NULL DEFAULT 0,
  size_bytes   BIGINT       NOT NULL DEFAULT 0,
  event_count  INT          NOT NULL DEFAULT 0,
  cols         INT          NOT NULL DEFAULT 80,
  term_rows    INT          NOT NULL DEFAULT 24 COMMENT '行数；rows 是 MySQL 保留字',
  status       VARCHAR(16)  NOT NULL COMMENT 'RUNNING / COMPLETED / FORCE_CLOSED / TRUNCATED',
  closed_by    VARCHAR(64)  NULL COMMENT '强制断开它的管理员',
  file_path    VARCHAR(255) NOT NULL COMMENT '相对录像目录的路径',
  KEY idx_rec_time (started_at),
  KEY idx_rec_user_time (username, started_at),
  KEY idx_rec_host_time (host_id, started_at),
  KEY idx_rec_session (session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='终端会话录像索引';

-- 校验
-- SHOW TABLES LIKE 'terminal_recording';
