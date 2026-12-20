-- ============================================================
-- 005: 对话式 Agent 的会话表
--
-- 2026-10-13 诊断方式根本变更：删除剧本诊断，改为对话式 Agent。
-- 会话取代了原来「一次诊断一个任务」的模型 —— 用户开一个会话连续提问，
-- AI 记得之前聊过什么。
--
-- transcript 存完整对话（含工具调用与结果）的 JSON。不拆成消息表：
-- 对话是整体读写，拆表只增加复杂度而没有查询收益。
--
-- 注意：旧的 diagnosis_* 三张表暂予保留 —— 论文里要写「方案对比与选型」，
-- 需要能说清固定剧本方案的实现与局限。功能上已不再使用。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS agent_session (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    title        VARCHAR(120) NOT NULL            COMMENT '会话标题，取自第一句提问',
    host_id      BIGINT       DEFAULT NULL        COMMENT '会话锚定的主机',
    transcript   MEDIUMTEXT   DEFAULT NULL        COMMENT '完整对话记录 JSON',
    status       VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/ARCHIVED',
    round_count  INT          DEFAULT NULL        COMMENT '已进行的对话轮次',
    created_by   VARCHAR(64)  NOT NULL,
    created_at   DATETIME     NOT NULL,
    updated_at   DATETIME     NOT NULL,
    PRIMARY KEY (id),
    KEY idx_session_updated (updated_at),
    KEY idx_session_user (created_by)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT '对话式 Agent 的会话';
