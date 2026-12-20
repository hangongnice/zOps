-- ============================================================
-- 059: 数据库实例登记表（2026-11-09）
--
-- 背景：平台此前只能通过 SSH 执行 shell 命令，运维人员想看一眼数据库
--      还得自己开终端。这里登记"哪台主机上跑着什么数据库"，平台再经
--      SSH 调用目标机上的客户端执行只读 SQL —— 与"不安装 agent"的定位一致。
--
-- 设计取舍：
--   * 只存 host_id，不做外键：主机删除后登记过的数据库仍可追溯。
--   * 口令用与主机密码相同的 AES-GCM 密钥加密后存 TEXT，
--     密钥换了就解不开，接口会给出"重新填写"的提示，而不是 500。
--   * db_user 用下划线命名，避免与 MySQL 保留字 user 冲突。
--   * (created_by) 用于"只能看自己登记的"这条权限规则。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS db_instance (
  id            BIGINT       NOT NULL AUTO_INCREMENT,
  name          VARCHAR(64)  NOT NULL COMMENT '展示名称',
  host_id       BIGINT       NOT NULL COMMENT 'host.id，数据库所在主机',
  engine        VARCHAR(16)  NOT NULL COMMENT 'mysql / postgres',
  port          INT          NOT NULL COMMENT '监听端口',
  db_user       VARCHAR(64)  NOT NULL COMMENT '登录账号',
  password_enc  TEXT         NOT NULL COMMENT 'AES-GCM 加密后的口令',
  note          VARCHAR(255) NULL     COMMENT '备注',
  created_by    VARCHAR(64)  NOT NULL COMMENT '登记人用户名',
  created_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_db_instance_host (host_id),
  KEY idx_db_instance_owner (created_by)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '数据库实例登记';
