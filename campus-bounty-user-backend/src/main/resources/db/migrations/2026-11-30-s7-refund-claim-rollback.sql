-- ============================================================================
-- 退款 / 售后协商单 —— 数据库迁移（回滚脚本）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty       (MySQL 8.0+ / InnoDB / utf8mb4)
-- 影响   : 删除协商单表与案件上的回指列。回滚会丢掉「协商经过」的历史，
--          但订单与资金不受影响：协商一致的钱当时已经结算完毕，
--          仍停留在 REFUNDING 的订单需要人工处理（脚本末尾会列出来）。
-- 日期   : 2026-11-30
-- ============================================================================

SET NAMES utf8mb4;

USE campus_bounty;

SELECT DATABASE() AS current_schema;

-- 回滚前先看一眼：协商中的订单在回滚后会卡在一个没有入口的状态里
SELECT 'orders_stuck_in_refunding' AS check_item, COUNT(*) AS amount
FROM trade_order WHERE status = 'REFUNDING';

DROP TABLE IF EXISTS t_refund_claim;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND INDEX_NAME = 'idx_case_refund_claim'
), 'DROP INDEX idx_case_refund_claim ON t_dispute_case', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND COLUMN_NAME = 'refund_claim_id'
), 'ALTER TABLE t_dispute_case DROP COLUMN refund_claim_id', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SELECT 't_dispute_case still intact' AS check_item,
       IF(COUNT(*) = 1, 'OK', 'FAIL') AS result
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case';
