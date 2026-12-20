-- ============================================================
-- 056: 主机资产属性扩展（2026-11-09）
--
-- 背景：host 表此前只存「连接一台机器需要的字段」（地址、端口、账号、
--      密码、指纹），列表页看起来是一份 SSH 连接清单，而不是资产台账。
--      答辩与日常使用都会被问到「这台机器在哪个环境、谁负责、
--      配置多少、什么时候到期、现在活没活着」。
--
-- 本次补充：
--   env / room / tags / owner        归属与分类
--   spec_cpu / spec_mem_mb / spec_disk_gb  规格（整数，便于筛选用量）
--   expire_at                        到期日（NULL = 长期）
--   status / last_check_at / last_check_error  可达性（由 HostProbeService 回写）
--
-- 幂等：MySQL 8 的 ADD COLUMN 不支持 IF NOT EXISTS，
--      按项目惯例查 information_schema.COLUMNS，已存在则跳过。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

-- 小工具：列不存在才执行 DDL
DROP PROCEDURE IF EXISTS add_host_column;
DELIMITER $$
CREATE PROCEDURE add_host_column(IN col_name VARCHAR(64), IN ddl TEXT)
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'host' AND COLUMN_NAME = col_name
  ) THEN
    SET @s := ddl;
    PREPARE stmt FROM @s;
    EXECUTE stmt;
    DEALLOCATE PREPARE stmt;
  END IF;
END$$
DELIMITER ;

CALL add_host_column('env',              'ALTER TABLE host ADD COLUMN env VARCHAR(32) NULL COMMENT ''环境：prod/pre/test/dev 或自定义''');
CALL add_host_column('room',             'ALTER TABLE host ADD COLUMN room VARCHAR(64) NULL COMMENT ''机房 / 区域''');
CALL add_host_column('tags',             'ALTER TABLE host ADD COLUMN tags VARCHAR(255) NULL COMMENT ''标签，逗号分隔''');
CALL add_host_column('owner',            'ALTER TABLE host ADD COLUMN owner VARCHAR(64) NULL COMMENT ''负责人（用户名或姓名）''');
CALL add_host_column('spec_cpu',         'ALTER TABLE host ADD COLUMN spec_cpu INT NULL COMMENT ''CPU 核数''');
CALL add_host_column('spec_mem_mb',      'ALTER TABLE host ADD COLUMN spec_mem_mb INT NULL COMMENT ''内存 MB''');
CALL add_host_column('spec_disk_gb',     'ALTER TABLE host ADD COLUMN spec_disk_gb INT NULL COMMENT ''磁盘 GB''');
CALL add_host_column('expire_at',        'ALTER TABLE host ADD COLUMN expire_at DATE NULL COMMENT ''到期日，NULL 表示长期''');
CALL add_host_column('status',           'ALTER TABLE host ADD COLUMN status VARCHAR(16) NOT NULL DEFAULT ''unknown'' COMMENT ''online/offline/unknown''');
CALL add_host_column('last_check_at',    'ALTER TABLE host ADD COLUMN last_check_at DATETIME(3) NULL COMMENT ''最近一次可达性探测时间''');
CALL add_host_column('last_check_error', 'ALTER TABLE host ADD COLUMN last_check_error VARCHAR(255) NULL COMMENT ''最近一次探测失败原因''');

DROP PROCEDURE add_host_column;

-- 资产筛选按「环境 + 状态」组合查
SET @idx_exists := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'host' AND INDEX_NAME = 'idx_host_env_status'
);
SET @ddl := IF(@idx_exists = 0,
  'CREATE INDEX idx_host_env_status ON host (env, status)',
  'SELECT ''idx_host_env_status 已存在，跳过'' AS msg');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 校验：
-- SHOW COLUMNS FROM host;
-- SELECT status, COUNT(*) FROM host GROUP BY status;
