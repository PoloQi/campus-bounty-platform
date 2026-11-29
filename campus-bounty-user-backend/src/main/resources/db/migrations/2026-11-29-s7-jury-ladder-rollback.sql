-- ============================================================================
-- 小法庭票源三级递补 —— 数据库迁移（回滚脚本）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty       (MySQL 8.0+ / InnoDB / utf8mb4)
-- 影响   : 删除本迁移新增的邀请表与两列，不触碰既有案件数据。
--          删除后案件退回「无轮次」状态，仅剩原 24h 到期即升级的行为。
-- 日期   : 2026-11-29
-- ============================================================================

SET NAMES utf8mb4;

USE campus_bounty;

SELECT DATABASE() AS current_schema;

-- ----------------------------------------------------------------------------
-- 1. 删除邀请留痕表
-- ----------------------------------------------------------------------------
DROP TABLE IF EXISTS t_jury_invite;

-- ----------------------------------------------------------------------------
-- 2. 删除两列
-- ----------------------------------------------------------------------------
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND COLUMN_NAME = 'jury_round'
), 'ALTER TABLE t_dispute_case DROP COLUMN jury_round', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND COLUMN_NAME = 'voting_started_at'
), 'ALTER TABLE t_dispute_case DROP COLUMN voting_started_at', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 3. 自检：案件表仍在
-- ----------------------------------------------------------------------------
SELECT 't_dispute_case still intact' AS check_item,
       IF(COUNT(*) = 1, 'OK', 'FAIL') AS result
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case';
