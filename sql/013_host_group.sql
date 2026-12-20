-- ============================================================
-- 013: 业务对象（主机分组）
--
-- 普通用户可以把若干台自己创建的主机关联成一个业务对象，
-- 诊断时选择这个对象，就一次面向组内主机排查。
-- 归属按 created_by 判定：只能管自己创建的对象，与主机规则一致。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS host_group (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    name        VARCHAR(64)  NOT NULL                COMMENT '对象名称，如「官网系统」',
    description VARCHAR(255) DEFAULT NULL            COMMENT '用途说明',
    created_by  VARCHAR(64)  NOT NULL                COMMENT '创建人用户名',
    created_at  DATETIME     NOT NULL,
    updated_at  DATETIME     NOT NULL,
    PRIMARY KEY (id),
    KEY idx_host_group_owner (created_by)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT '业务对象（主机分组）';

CREATE TABLE IF NOT EXISTS host_group_member (
    group_id BIGINT NOT NULL,
    host_id  BIGINT NOT NULL,
    PRIMARY KEY (group_id, host_id),
    KEY idx_host_group_member_host (host_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT '业务对象与主机的关联';

-- 校验
-- SELECT * FROM host_group;
-- SELECT * FROM host_group_member;
