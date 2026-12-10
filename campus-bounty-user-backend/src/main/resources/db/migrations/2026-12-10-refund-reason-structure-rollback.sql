-- ============================================================================
-- 退款原因结构化 —— 数据库迁移（回滚脚本，Phase 1）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty       (MySQL 8.0+ / InnoDB / utf8mb4)
-- 影响   : 删除协商单与案件上的三列。历史数据不丢：damage_level 一直由
--          服务端在落库前派生好，删掉三列后仍能按旧口径展示与查表。
--          仍在协商中的单据会丢掉「当时选的是哪个子原因」，但不影响资金。
-- 日期   : 2026-12-10
-- ============================================================================

SET NAMES utf8mb4;

USE campus_bounty;

SELECT DATABASE() AS current_schema;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_refund_claim' AND COLUMN_NAME = 'remedy_type'
), 'ALTER TABLE t_refund_claim DROP COLUMN remedy_type', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_refund_claim' AND COLUMN_NAME = 'impact_scope'
), 'ALTER TABLE t_refund_claim DROP COLUMN impact_scope', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_refund_claim' AND COLUMN_NAME = 'sub_reason_code'
), 'ALTER TABLE t_refund_claim DROP COLUMN sub_reason_code', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND COLUMN_NAME = 'remedy_type'
), 'ALTER TABLE t_dispute_case DROP COLUMN remedy_type', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND COLUMN_NAME = 'impact_scope'
), 'ALTER TABLE t_dispute_case DROP COLUMN impact_scope', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND COLUMN_NAME = 'sub_reason_code'
), 'ALTER TABLE t_dispute_case DROP COLUMN sub_reason_code', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- 回滚后仍应能按旧口径判责：damage_level 必须还在且非空
SELECT 't_refund_claim.damage_level' AS check_item,
       IF(COUNT(*) = 1 AND MAX(IS_NULLABLE) = 'NO', 'OK', 'FAIL') AS result
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_refund_claim' AND COLUMN_NAME = 'damage_level'
UNION ALL
SELECT 't_dispute_case.damage_level',
       IF(COUNT(*) = 1, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND COLUMN_NAME = 'damage_level';
