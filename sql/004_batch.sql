-- ============================================================
-- 004: 批量执行 —— 一次在全部主机上跑同一条只读命令
--
-- 安全边界（与主设计一致）：
--   批量模式【只执行只读命令】。一次改坏 N 台机器是不可接受的，
--   所以 Agent 在批量模式下同样没有写权限，护栏照常逐台生效。
--
-- host_addr 冗余存一份主机地址：主机被删除后，历史记录仍然读得懂
-- （与 command_audit 故意不建外键是同一个考虑）。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS batch_task (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    question    VARCHAR(500) NOT NULL                COMMENT '用户原始提问',
    command     VARCHAR(2000) NOT NULL               COMMENT '实际在所有主机上执行的命令',
    mode        VARCHAR(16)  NOT NULL                COMMENT 'AI=模型选命令 / DIRECT=用户直接给命令',
    host_count  INT          NOT NULL                COMMENT '目标主机数',
    ok_count    INT          DEFAULT NULL            COMMENT '执行成功的主机数',
    status      VARCHAR(16)  NOT NULL                COMMENT 'RUNNING/SUCCESS/FAILED',
    ai_summary  MEDIUMTEXT   DEFAULT NULL            COMMENT '模型对全部结果的汇总',
    error_message VARCHAR(500) DEFAULT NULL,
    model_used  VARCHAR(64)  DEFAULT NULL,
    total_ms    INT          DEFAULT NULL,
    created_by  VARCHAR(64)  NOT NULL,
    created_at  DATETIME     NOT NULL,
    finished_at DATETIME     DEFAULT NULL,
    PRIMARY KEY (id),
    KEY idx_batch_created (created_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT '一次批量执行';

CREATE TABLE IF NOT EXISTS batch_host_result (
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    batch_id    BIGINT      NOT NULL,
    host_id     BIGINT      DEFAULT NULL             COMMENT '主机删除后置空，历史仍保留',
    host_name   VARCHAR(64) NOT NULL                 COMMENT '当时的显示名',
    host_addr   VARCHAR(160) NOT NULL                COMMENT '当时的地址，便于事后追溯',
    ok          TINYINT     NOT NULL DEFAULT 0       COMMENT '是否执行成功（连接成功且退出码为0）',
    exit_code   INT         DEFAULT NULL,
    stdout      MEDIUMTEXT  DEFAULT NULL,
    stderr      MEDIUMTEXT  DEFAULT NULL,
    exec_ms     INT         DEFAULT NULL,
    error_message VARCHAR(500) DEFAULT NULL          COMMENT '连接/执行层面的错误',
    created_at  DATETIME    NOT NULL,
    PRIMARY KEY (id),
    KEY idx_bhr_batch (batch_id),
    UNIQUE KEY uk_bhr_batch_host (batch_id, host_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT '批量执行中每台主机的单独结果';
