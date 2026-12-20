-- ============================================================
-- 072: 创建资源锁表（企业版协作）（2026-11-11）
--
-- 背景：多人协作时需要防止冲突，比如：
--      - A 正在诊断某台主机时，B 应该看到"占用中"标记
--      - A 正在修改某个巡检策略时，B 不应该同时修改
--
-- 设计：
--   - 资源类型：HOST（主机）/ INSPECTION（巡检策略）/ SCHEDULE（定时任务）
--   - 锁超时：如果用户断线或忘记释放，30 分钟后自动释放
--   - 软锁：只做标记提示，不强制阻止（避免卡死）
--
-- 幂等：先检查表是否存在，存在则跳过创建
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS resource_lock (
  id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '锁 ID',
  resource_type ENUM('HOST', 'INSPECTION', 'SCHEDULE', 'GROUP') NOT NULL COMMENT '资源类型',
  resource_id BIGINT NOT NULL COMMENT '资源 ID',
  user_id BIGINT NOT NULL COMMENT '持锁用户 ID',
  username VARCHAR(50) NOT NULL COMMENT '持锁用户名（冗余，方便显示）',
  action VARCHAR(50) NULL COMMENT '当前操作描述',
  locked_at DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '加锁时间',
  expires_at DATETIME NOT NULL COMMENT '过期时间（自动释放）',
  UNIQUE KEY uk_resource (resource_type, resource_id),
  KEY idx_lock_user (user_id),
  KEY idx_lock_expires (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='资源锁表（协作冲突提示）';

-- 校验：
-- SELECT * FROM resource_lock;
