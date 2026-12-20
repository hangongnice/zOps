-- ============================================================
-- 002: 主机表 + 命令审计表
--
-- 密码以 AES-256-GCM 密文存储（见 CryptoService），库里不存在明文。
-- host_key_fp 存的是 SSH 主机密钥指纹，首次连接后写入，之后每次比对，
-- 不一致即拒绝连接 —— 防止中间人替换服务器。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS host (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    name            VARCHAR(64)  NOT NULL                COMMENT '显示名',
    host            VARCHAR(128) NOT NULL                COMMENT 'IP 或域名',
    port            INT          NOT NULL DEFAULT 22,
    username        VARCHAR(64)  NOT NULL,
    password_enc    VARBINARY(512) NOT NULL             COMMENT 'AES-256-GCM 密文：[12B IV][密文+16B tag] 的 Base64',
    os_desc         VARCHAR(64)  DEFAULT NULL            COMMENT '连通后自动探测填写',
    host_key_type   VARCHAR(32)  DEFAULT NULL            COMMENT '如 ssh-ed25519',
    host_key_fp     VARCHAR(160) DEFAULT NULL            COMMENT '首次连接时记录，之后每次比对',
    note            VARCHAR(255) DEFAULT NULL,
    created_at      DATETIME     NOT NULL,
    updated_at      DATETIME     NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_host_host_port_username (host, port, username)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT '被诊断主机';

CREATE TABLE IF NOT EXISTS command_audit (
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    host_id       BIGINT      DEFAULT NULL               COMMENT '主机被删后仍保留审计，故不设外键约束',
    operator      VARCHAR(64) NOT NULL                    COMMENT '触发者：登录用户名',
    command       TEXT        NOT NULL                    COMMENT '原始命令全文',
    source        VARCHAR(16) NOT NULL                    COMMENT 'MANUAL=人工输入 / AGENT=AI 自动',
    allowed       TINYINT     NOT NULL DEFAULT 1          COMMENT '是否通过 CommandGuard',
    reject_reason VARCHAR(255) DEFAULT NULL,
    exit_code     INT         DEFAULT NULL,
    stdout        MEDIUMTEXT  DEFAULT NULL,
    stderr        MEDIUMTEXT  DEFAULT NULL,
    duration_ms   INT         DEFAULT NULL,
    created_at    DATETIME    NOT NULL,
    PRIMARY KEY (id),
    KEY idx_audit_host_created (host_id, created_at),
    KEY idx_audit_operator (operator)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT '命令执行审计（只增不改不删）';
