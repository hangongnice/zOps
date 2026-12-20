-- ============================================================
-- 080：虚拟机镜像库（ISO）
--
-- 背景：虚拟机页的「镜像」页签要在平台侧登记镜像记录，支持三种来源：
--   1. server   —— 目标机上已有的文件，平台只校验路径存在，不搬运字节
--   2. upload   —— 从浏览器分片上传到应用服务器，再流式送到目标机
--   3. download —— 由目标机自己 wget 到指定目录
--
-- 状态流转：pending（待导入）→ transferring（上传/下载中）→ ready（就绪）
--          失败为 failed，源文件被删为 missing。
-- 「镜像是否真实存在」最终以目标机上的文件为准：列表读取时会逐条探测，
-- 探测不到的把 status 展示成 missing，但不改库里的记录。
--
-- 幂等：表已存在则跳过
--
-- 唯一键用 path(700) 前缀：path 是 VARCHAR(1024)，utf8mb4 下整列索引 4096 字节，
-- 超过 InnoDB 3072 字节上限会直接 ERROR 1071，整张表建不出来。
-- 本脚本此前未在任何库执行过，所以直接在此修正，不另开升级脚本。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS vm_iso (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '记录 ID',
  host_id BIGINT NOT NULL COMMENT '所属主机',
  name VARCHAR(200) NOT NULL COMMENT '展示名称',
  type VARCHAR(40) NOT NULL DEFAULT '' COMMENT '发行版标识，debian/ubuntu/centos 等',
  source VARCHAR(20) NOT NULL DEFAULT 'server' COMMENT '来源：server / upload / download',
  path VARCHAR(1024) NOT NULL COMMENT '目标机上的绝对路径',
  status VARCHAR(20) NOT NULL DEFAULT 'ready' COMMENT 'ready / transferring / failed / pending',
  size_bytes BIGINT NOT NULL DEFAULT 0 COMMENT '文件大小；0 表示尚未探测',
  description VARCHAR(255) DEFAULT NULL COMMENT '描述',
  error VARCHAR(500) DEFAULT NULL COMMENT '失败原因',
  created_by VARCHAR(64) DEFAULT NULL COMMENT '创建人',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (id),
  UNIQUE KEY uk_vm_iso_path (path(700)),
  KEY idx_vm_iso_host (host_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='虚拟机镜像库（记录 + 目标机路径）';

-- 校验：
-- SELECT id, host_id, name, source, path, status FROM vm_iso ORDER BY id DESC LIMIT 20;
