-- ============================================================
-- 078: 平台创建过的容器
--
-- 背景：容器页新增「创建容器 / 拉取镜像 / 删除镜像」等写能力，
-- 需要记录「谁通过平台建了哪个容器、当时填了什么」，供事后追溯。
--
-- 重要：容器本身的状态（是否在跑、被谁删了）**一律以目标机上的 docker 为准**。
-- 这张表只回答「这个容器是不是从平台上建的」，不参与任何状态判断，
-- 也不会因为 docker 里没有对应容器而自动删除记录。
--
-- env 里可能含口令（MYSQL_ROOT_PASSWORD 之类），与审计表同一口径：
-- 平台不额外加密，但审计里记录的创建命令同样会脱敏展示。
--
-- 幂等：表已存在则跳过
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS container_record (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '记录 ID',
  host_id BIGINT NOT NULL COMMENT '目标主机',
  name VARCHAR(64) NOT NULL COMMENT '容器名（docker run --name）',
  image VARCHAR(255) NOT NULL COMMENT '镜像名 [registry/]repo[:tag]',
  ports TEXT NULL COMMENT '端口映射，一行一条 hostPort:containerPort',
  volumes TEXT NULL COMMENT '挂载，一行一条 hostPath:containerPath',
  env TEXT NULL COMMENT '环境变量，一行一条 KEY=VALUE',
  created_by VARCHAR(64) NOT NULL COMMENT '创建人账号（冗余保存，账号删除后仍可追溯）',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  note VARCHAR(255) NULL COMMENT '备注',
  KEY idx_container_record_host (host_id, created_at),
  KEY idx_container_record_creator (created_by, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='平台创建的容器记录（状态以 docker 为准）';

-- 校验：
-- SELECT id, host_id, name, image, created_by, created_at FROM container_record ORDER BY id DESC LIMIT 20;
