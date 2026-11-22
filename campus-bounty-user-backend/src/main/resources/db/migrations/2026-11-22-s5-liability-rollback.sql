-- ============================================================================
-- S5 · 判责体系迭代 —— 数据库回滚
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty
-- 作用   : 撤销 2026-11-22-s5-liability.sql 的全部变更
-- ----------------------------------------------------------------------------
-- ⚠️ 会丢失数据：
--    t_rule_catalog / t_rule_catalog_history / t_penalty / t_verdict_appeal
--    四张表整表删除；t_dispute_case.liability 等 7 列、t_verdict 的 5 列、
--    trade_order 的取消分级 4 列全部移除。S5 上线后回滚等于放弃判责历史。
--    正式环境请先备份：
--      mysqldump -h<host> -u<user> -p campus_bounty \
--        t_rule_catalog t_rule_catalog_history t_penalty t_verdict_appeal > s5_backup.sql
-- 特性   : 幂等，可重复执行。
-- 日期   : 2026-11-22
-- ============================================================================

SET NAMES utf8mb4;

SET SESSION group_concat_max_len = 8192;

-- 目标库：如你的库名不是 campus_bounty，只改这一行
USE campus_bounty;

SELECT DATABASE() AS current_schema;


-- ============================================================================
-- 1. 视图
-- ============================================================================
DROP VIEW IF EXISTS v_verdict_liability;


-- ============================================================================
-- 2. 索引（先于列，避免删列时连带索引报错无法预期）
-- ============================================================================
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case'
      AND INDEX_NAME = 'idx_case_appeal_deadline'
), 'DROP INDEX idx_case_appeal_deadline ON t_dispute_case', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_case_evidence'
      AND INDEX_NAME = 'idx_evidence_round'
), 'DROP INDEX idx_evidence_round ON t_case_evidence', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;


-- ============================================================================
-- 3. 移除新增列
-- ============================================================================

-- 3.1 t_dispute_case
SELECT GROUP_CONCAT(CONCAT('DROP COLUMN ', c.COLUMN_NAME) ORDER BY c.ORDINAL_POSITION SEPARATOR ', ')
INTO @drop_case
FROM information_schema.COLUMNS AS c
WHERE c.TABLE_SCHEMA = DATABASE() AND c.TABLE_NAME = 't_dispute_case'
  AND c.COLUMN_NAME IN ('liability', 'damage_level', 'rule_code', 'rule_version',
                        'liability_note', 'appeal_deadline', 'late_respond');

SET @sql = IF(@drop_case IS NULL, 'DO 0', CONCAT('ALTER TABLE t_dispute_case ', @drop_case));
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- 3.2 t_verdict
SELECT GROUP_CONCAT(CONCAT('DROP COLUMN ', c.COLUMN_NAME) ORDER BY c.ORDINAL_POSITION SEPARATOR ', ')
INTO @drop_verdict
FROM information_schema.COLUMNS AS c
WHERE c.TABLE_SCHEMA = DATABASE() AND c.TABLE_NAME = 't_verdict'
  AND c.COLUMN_NAME IN ('liability', 'damage_level', 'ratio', 'rule_code', 'rule_version');

SET @sql = IF(@drop_verdict IS NULL, 'DO 0', CONCAT('ALTER TABLE t_verdict ', @drop_verdict));
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- 3.3 t_case_evidence
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_case_evidence' AND COLUMN_NAME = 'round_no'
), 'ALTER TABLE t_case_evidence DROP COLUMN round_no', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- 3.4 trade_order
SELECT GROUP_CONCAT(CONCAT('DROP COLUMN ', c.COLUMN_NAME) ORDER BY c.ORDINAL_POSITION SEPARATOR ', ')
INTO @drop_order
FROM information_schema.COLUMNS AS c
WHERE c.TABLE_SCHEMA = DATABASE() AND c.TABLE_NAME = 'trade_order'
  AND c.COLUMN_NAME IN ('cancel_by', 'cancel_reason', 'cancel_penalty', 'cancelled_at');

SET @sql = IF(@drop_order IS NULL, 'DO 0', CONCAT('ALTER TABLE trade_order ', @drop_order));
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;


-- ============================================================================
-- 4. 删除新增表（无外键约束，顺序无关）
-- ============================================================================
DROP TABLE IF EXISTS t_verdict_appeal;
DROP TABLE IF EXISTS t_penalty;
DROP TABLE IF EXISTS t_rule_catalog_history;
DROP TABLE IF EXISTS t_rule_catalog;


-- ============================================================================
-- 5. 回滚自检：应全部为 OK
-- ============================================================================
SELECT 'S5 表已移除' AS check_item, COUNT(*) AS actual, 0 AS expected,
       IF(COUNT(*) = 0, 'OK', 'FAIL') AS result
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME IN ('t_rule_catalog', 't_rule_catalog_history', 't_penalty', 't_verdict_appeal')
UNION ALL
SELECT 't_dispute_case 残留 S5 列', COUNT(*), 0, IF(COUNT(*) = 0, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case'
  AND COLUMN_NAME IN ('liability', 'damage_level', 'rule_code', 'rule_version',
                      'liability_note', 'appeal_deadline', 'late_respond')
UNION ALL
SELECT 't_verdict 残留 S5 列', COUNT(*), 0, IF(COUNT(*) = 0, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_verdict'
  AND COLUMN_NAME IN ('liability', 'damage_level', 'ratio', 'rule_code', 'rule_version')
UNION ALL
SELECT 'trade_order 残留 S5 列', COUNT(*), 0, IF(COUNT(*) = 0, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_order'
  AND COLUMN_NAME IN ('cancel_by', 'cancel_reason', 'cancel_penalty', 'cancelled_at')
UNION ALL
SELECT 'S4 载体仍完好', COUNT(*), 4, IF(COUNT(*) = 4, 'OK', 'FAIL')
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME IN ('t_payment_order', 't_delivery', 't_dispute_case', 't_jury_task');
