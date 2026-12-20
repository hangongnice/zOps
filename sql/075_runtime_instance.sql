-- ============================================================
-- 075: 运行环境实例登记表（2026-11-13）
--
-- 背景：平台提供「运行环境」管理能力——先探测目标机上有没有
--      Node.js / Python / Java / Go / PHP，需要时用系统包管理器安装，
--      再基于某个解释器版本建「环境实例」（一个版本 + 一组依赖），
--      目录落在 /opt/aiops/runtimes/{name}。
--
-- 设计取舍：
--   * 只登记「实例」这一层：类型是否已安装、版本号随时会变，属于探测结果，
--     每次读主机现算，不入库（否则表里会存一堆过期事实）。
--   * 只存 host_id，不建外键：主机删除后登记过的实例仍可追溯。
--   * (host_id, name) 唯一：同一台主机上实例名不能重复，否则 /opt/aiops/runtimes/{name}
--     会互相覆盖。索引既是业务约束也是并发兜底（应用层先查后写有竞态窗口）。
--   * path 存完整目录：以后目录规则改了，老实例还认得自己的位置。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS runtime_instance (
  id          BIGINT       NOT NULL AUTO_INCREMENT,
  host_id     BIGINT       NOT NULL COMMENT 'host.id，实例所在主机',
  name        VARCHAR(64)  NOT NULL COMMENT '实例名，也是目录名',
  type        VARCHAR(16)  NOT NULL COMMENT 'node / python / java / go / php',
  version     VARCHAR(32)  NOT NULL COMMENT '平台白名单里的版本号',
  path        VARCHAR(255) NOT NULL COMMENT '实例目录，固定为 /opt/aiops/runtimes/{name}',
  created_by  VARCHAR(64)  NOT NULL COMMENT '创建人用户名',
  created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_runtime_instance_name (host_id, name),
  KEY idx_runtime_instance_owner (created_by)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '运行环境实例登记';
