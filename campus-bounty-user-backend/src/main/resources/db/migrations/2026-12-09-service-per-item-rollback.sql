-- ============================================================================
-- 技能服务：按件计价（回滚脚本）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty (MySQL 8.0+)
-- 作用   : 删除 trade_order.item_count
-- 注意   : 先把按件计价的帖子改回预约固定价，再删列。
--          否则页面上会留下「billing_mode=PER_ITEM、但没有件数列」的帖子：
--          前端仍显示按件，后端下单时无处落件数，只能报错。
-- 日期   : 2026-12-09
-- ============================================================================

SET NAMES utf8mb4;
USE campus_bounty;

SELECT DATABASE() AS current_schema;

-- 1. 按件计价的帖子退回预约固定价（与 2026-12-07 脚本的缺省口径一致）
UPDATE trade_post
SET billing_mode = 'FIXED_SLOT'
WHERE billing_mode = 'PER_ITEM';

-- 2. 删列（幂等）
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'trade_order'
      AND COLUMN_NAME = 'item_count'
), 'ALTER TABLE trade_order DROP COLUMN item_count', 'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 3. 自检
SELECT 'trade_order.item_count_removed' AS check_item,
       IF(COUNT(*) = 0, 'OK', 'FAIL') AS result
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME = 'trade_order'
  AND COLUMN_NAME = 'item_count'
UNION ALL
SELECT 'no_per_item_posts_left',
       IF(COUNT(*) = 0, 'OK', 'FAIL')
FROM trade_post
WHERE billing_mode = 'PER_ITEM';
