-- ============================================================
-- 015: 资源对象区分「业务对象」和「集群」
--
-- 逻辑集群复用主机分组：节点就是主机。
-- 旧数据全部按 GROUP 处理，不改变已有对象的含义。
-- 幂等：先查 information_schema，重复执行无副作用。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'host_group'
    AND COLUMN_NAME = 'type'
);

SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE host_group ADD COLUMN type VARCHAR(16) NOT NULL DEFAULT ''GROUP'' COMMENT ''GROUP=业务对象 / CLUSTER=逻辑集群'' AFTER description',
  'SELECT ''type 已存在，跳过'' AS msg');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 校验
-- SHOW COLUMNS FROM host_group LIKE 'type';
