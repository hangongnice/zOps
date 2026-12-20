-- ============================================================
-- 060: 活动告警唯一性兜底（2026-11-09）
--
-- 背景：058 的 (rule_id, host_id, status) 只是普通索引。两次并发判定
--      可能同时读到「没有活动告警」，随后各插一条，导致重复告警与重复通知；
--      AlertEngine 的「先查再插」本身挡不住双事务/双实例竞争。
--
-- 设计：
--   * 生成列 active_slot：未恢复（open/ack）= 1，已恢复 = NULL。
--   * 唯一索引 (rule_id, host_id, active_slot)：同一规则+主机最多一条活动告警；
--     已恢复记录 active_slot 为 NULL，MySQL 唯一索引允许多个 NULL，
--     因此历史记录可以保留多条，恢复后再次触发也能新建下一轮。
--   * 不直接对 (rule_id, host_id) 建唯一索引，否则恢复后无法再告警。
--
-- 旧数据收敛（不盲删）：
--   迁移前若已有并发产生的多条活动记录，保留 id 最大的一条作为当前活动告警，
--   把同组的 fire_count / first_at / last_at 合并到保留行；
--   其余行改为 resolved 并在 note 注明收敛原因，历史行全部保留。
--
-- 幂等：列与索引都按 information_schema 判断后执行；重复执行时收敛临时表为空。
-- 依赖：必须先执行 058（ops_alert 表与 status/fire_count 等列）。
-- ============================================================

USE aiops;
SET NAMES utf8mb4;

-- ---------- 1. 生成列 active_slot ----------
SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'ops_alert' AND COLUMN_NAME = 'active_slot'
);
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE ops_alert ADD COLUMN active_slot TINYINT GENERATED ALWAYS AS (CASE WHEN status = ''resolved'' THEN NULL ELSE 1 END) STORED COMMENT ''活动告警槽位：未恢复=1，已恢复=NULL''',
  'SELECT ''ops_alert.active_slot 已存在，跳过'' AS msg');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------- 2. 收敛历史重复活动记录（先收敛，再建唯一索引） ----------
DROP TEMPORARY TABLE IF EXISTS tmp_ops_alert_active_dupes;
CREATE TEMPORARY TABLE tmp_ops_alert_active_dupes AS
SELECT rule_id,
       host_id,
       MAX(id)       AS keep_id,
       SUM(fire_count) AS total_fire,
       MIN(first_at) AS first_at,
       MAX(last_at)  AS last_at
FROM ops_alert
WHERE status <> 'resolved'
GROUP BY rule_id, host_id
HAVING COUNT(*) > 1;

-- 非保留行转为 resolved，保留原始行与备注，不删除历史。
UPDATE ops_alert a
JOIN tmp_ops_alert_active_dupes d
  ON a.rule_id = d.rule_id AND a.host_id = d.host_id
SET a.status = 'resolved',
    a.resolved_at = COALESCE(a.resolved_at, NOW(3)),
    a.note = LEFT(CONCAT(
      COALESCE(a.note, ''),
      CASE WHEN a.note IS NULL OR a.note = '' THEN '' ELSE '；' END,
      '迁移060：重复活动告警收敛，保留 id=', d.keep_id
    ), 255)
WHERE a.id <> d.keep_id AND a.status <> 'resolved';

-- 保留行合并次数与时间窗，避免收敛造成计数/时间信息丢失。
UPDATE ops_alert a
JOIN tmp_ops_alert_active_dupes d ON a.id = d.keep_id
SET a.fire_count = d.total_fire,
    a.first_at = d.first_at,
    a.last_at = d.last_at;

DROP TEMPORARY TABLE tmp_ops_alert_active_dupes;

-- ---------- 3. 活动告警唯一索引 ----------
SET @idx_exists := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'ops_alert'
    AND INDEX_NAME = 'uq_ops_alert_active'
);
SET @ddl := IF(@idx_exists = 0,
  'CREATE UNIQUE INDEX uq_ops_alert_active ON ops_alert (rule_id, host_id, active_slot)',
  'SELECT ''uq_ops_alert_active 已存在，跳过'' AS msg');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 校验：
-- SHOW INDEX FROM ops_alert WHERE Key_name = 'uq_ops_alert_active';
-- SELECT rule_id, host_id, COUNT(*) FROM ops_alert
--  WHERE status <> 'resolved' GROUP BY rule_id, host_id HAVING COUNT(*) > 1;
