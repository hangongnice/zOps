-- ============================================================
-- 003: 诊断三表 —— 任务 / 步骤 / 报告
--
-- 遗留表：diagnosis_task / diagnosis_step / diagnosis_report 已被
-- agent_session / agent_session_event 取代，应用不再读写这三张表。
-- 保留在脚本里是为了让已部署库与新装库的表结构保持一致，不要在新代码里使用。
-- 运行时的「可追溯」由 agent_session_event 与 command_audit 两张表承担。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS diagnosis_task (
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    host_id       BIGINT      NOT NULL,
    fault_type    VARCHAR(32) NOT NULL                COMMENT 'SERVICE_DOWN 等，对应剧本标识',
    question      VARCHAR(500) NOT NULL               COMMENT '用户原始提问',
    params_json   VARCHAR(1000) DEFAULT NULL          COMMENT '剧本变量，如 {"service":"nginx"}',
    status        VARCHAR(16) NOT NULL                COMMENT 'RUNNING/SUCCESS/FAILED/ABORTED',
    error_message VARCHAR(500) DEFAULT NULL,
    model_used    VARCHAR(64)  DEFAULT NULL          COMMENT '实际使用的模型名',
    provider_used VARCHAR(32)  DEFAULT NULL,
    total_ms      INT         DEFAULT NULL,
    step_count    INT         DEFAULT NULL,
    created_by    VARCHAR(64) NOT NULL,
    created_at    DATETIME    NOT NULL,
    finished_at   DATETIME    DEFAULT NULL,
    PRIMARY KEY (id),
    KEY idx_task_host_created (host_id, created_at),
    KEY idx_task_status (status)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT '一次诊断任务';

CREATE TABLE IF NOT EXISTS diagnosis_step (
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    task_id       BIGINT      NOT NULL,
    step_no       INT         NOT NULL                COMMENT '第几步',
    step_name     VARCHAR(64) NOT NULL,
    command       TEXT        NOT NULL                COMMENT '变量替换后、实际执行的命令',
    raw_command   VARCHAR(2000) NOT NULL              COMMENT '替换前的原始命令模板，便于复现',
    stdout        MEDIUMTEXT  DEFAULT NULL,
    stderr        MEDIUMTEXT  DEFAULT NULL,
    exit_code     INT         DEFAULT NULL,
    interpretation VARCHAR(4000) DEFAULT NULL         COMMENT '模型对这一步输出的解读',
    llm_ms        INT         DEFAULT NULL            COMMENT '这一步的模型耗时',
    exec_ms       INT         DEFAULT NULL            COMMENT '这一步的命令执行耗时',
    created_at    DATETIME    NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_step_task_no (task_id, step_no)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT '诊断的每一步（推理过程留痕）';

CREATE TABLE IF NOT EXISTS diagnosis_report (
    id           BIGINT      NOT NULL AUTO_INCREMENT,
    task_id      BIGINT      NOT NULL,
    severity     VARCHAR(16)  NOT NULL                COMMENT '高危/中危/低危',
    root_cause   TEXT         NOT NULL,
    evidence     MEDIUMTEXT   DEFAULT NULL,
    fix_command  TEXT         DEFAULT NULL            COMMENT '模型给的修复命令，NULL=不认为需要修',
    confidence   VARCHAR(8)   NOT NULL                COMMENT '高/中/低',
    fix_status   VARCHAR(16)  DEFAULT NULL            COMMENT 'NOT_APPLIED/APPLIED/FAILED/VERIFIED',
    fix_verify   MEDIUMTEXT   DEFAULT NULL            COMMENT '修复后的自动复查结果',
    created_at   DATETIME     NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_report_task (task_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT '诊断报告';
