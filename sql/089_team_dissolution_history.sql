-- 089：解散团队时保留团队和当时成员关系，用于受限追溯历史。
USE aiops;
SET NAMES utf8mb4;
SET @col_exists := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME = 'team' AND COLUMN_NAME = 'dissolved_at');
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE team ADD COLUMN dissolved_at DATETIME(3) NULL COMMENT ''解散时间，NULL 表示有效团队''',
  'SELECT ''team.dissolved_at 已存在，跳过'' AS msg');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
