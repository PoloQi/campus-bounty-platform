-- ============================================================================
-- 悬赏达人榜与定向邀请 —— 数据库迁移（回滚脚本）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty       (MySQL 8.0+ / InnoDB / utf8mb4)
-- 影响   : 只删除本迁移新增的索引与列，不触碰 trade_post 既有列与数据。
-- 日期   : 2026-11-28
-- ============================================================================

SET NAMES utf8mb4;

USE campus_bounty;

SELECT DATABASE() AS current_schema;

-- ----------------------------------------------------------------------------
-- 1. 删除索引
-- ----------------------------------------------------------------------------
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_post' AND INDEX_NAME = 'idx_trade_post_invited'
), 'DROP INDEX idx_trade_post_invited ON trade_post', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 2. 删除列
-- ----------------------------------------------------------------------------
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_post' AND COLUMN_NAME = 'invited_seller_id'
), 'ALTER TABLE trade_post DROP COLUMN invited_seller_id', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 3. 自检：表仍在
-- ----------------------------------------------------------------------------
SELECT 'trade_post still intact' AS check_item,
       IF(COUNT(*) = 1, 'OK', 'FAIL') AS result
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_post';