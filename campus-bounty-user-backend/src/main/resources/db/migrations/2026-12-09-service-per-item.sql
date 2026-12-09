-- ============================================================================
-- 技能服务：按件计价（前向脚本）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty (MySQL 8.0+ / InnoDB / utf8mb4)
-- 前置   : 已执行 2026-12-07-service-billing-cover.sql
-- 特性   : 幂等。只给 trade_order 加一列，不需要改 billing_mode 的宽度
--          （'PER_ITEM' 8 个字符，现有 VARCHAR(16) 装得下）。
-- 回滚   : 2026-12-09-service-per-item-rollback.sql
-- 日期   : 2026-12-09
-- ============================================================================

SET NAMES utf8mb4;
USE campus_bounty;

SELECT DATABASE() AS current_schema;

-- 1. trade_order.item_count：按件计价订单买了几件；其余成交方式与悬赏为 NULL
--
-- 金额本身是 `每件单价 × 件数` 算出来的，看起来可以从 amount 反推件数——
-- 但单价会变（服务者随时能改价），反推出来的数字第二天就对不上了。
-- 件数是一个独立的事实，必须单独落库，售后判「少送两件该退多少」也要用它。
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'trade_order'
      AND COLUMN_NAME = 'item_count'
), 'SELECT 1', 'ALTER TABLE trade_order ADD COLUMN item_count INT NULL COMMENT ''按件计价订单的件数''');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 2. 自检
SELECT 'trade_order.item_count' AS check_item,
       IF(COUNT(*) = 1, 'OK', 'FAIL') AS result
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME = 'trade_order'
  AND COLUMN_NAME = 'item_count'
UNION ALL
SELECT 'billing_mode_can_hold_per_item',
       IF(CHARACTER_MAXIMUM_LENGTH >= CHAR_LENGTH('PER_ITEM'), 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME = 'trade_post'
  AND COLUMN_NAME = 'billing_mode'
UNION ALL
SELECT 'per_item_orders_all_have_count',
       IF(COUNT(*) = 0, 'OK', 'FAIL')
FROM trade_order o
JOIN trade_post p ON p.id = o.post_id
WHERE p.billing_mode = 'PER_ITEM'
  AND o.item_count IS NULL;
