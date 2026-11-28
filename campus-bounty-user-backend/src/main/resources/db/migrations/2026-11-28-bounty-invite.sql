-- ============================================================================
-- 悬赏达人榜与定向邀请 —— 数据库迁移（前向脚本）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty       (MySQL 8.0+ / InnoDB / utf8mb4)
-- 前置   : 已对当前库执行过 db/schema.sql 及 2026-11-22 ~ 2026-11-27 迁移
-- 特性   : 幂等。只新增 trade_post.invited_seller_id 与索引，不改写既有数据。
--          NULL 表示公开悬赏；非 NULL 表示定向邀请，仅该用户可接。
-- 影响   : 只新增列与索引，不删除、不改写既有列定义。
-- 回滚   : 2026-11-28-bounty-invite-rollback.sql
-- 日期   : 2026-11-28
-- ============================================================================

SET NAMES utf8mb4;

-- 目标库：如你的库名不是 campus_bounty，只改这一行
USE campus_bounty;

SELECT DATABASE() AS current_schema;

-- ----------------------------------------------------------------------------
-- 1. trade_post：定向邀请的接单人
-- ----------------------------------------------------------------------------
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_post' AND COLUMN_NAME = 'invited_seller_id'
), 'DO 0', 'ALTER TABLE trade_post ADD COLUMN invited_seller_id BIGINT NULL COMMENT ''定向邀请的接单人；NULL 表示公开悬赏'' AFTER address');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 2. 索引：按被邀请人取「我收到的邀请」，并覆盖状态与排序
-- ----------------------------------------------------------------------------
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_post' AND INDEX_NAME = 'idx_trade_post_invited'
), 'DO 0', 'CREATE INDEX idx_trade_post_invited ON trade_post (invited_seller_id, status, id)');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 3. 自检
-- ----------------------------------------------------------------------------
SELECT 'trade_post.invited_seller_id' AS check_item,
       IF(COUNT(*) = 1, 'OK', 'FAIL') AS result
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_post' AND COLUMN_NAME = 'invited_seller_id'
UNION ALL
SELECT 'idx_trade_post_invited',
       IF(COUNT(*) > 0, 'OK', 'FAIL')
FROM information_schema.STATISTICS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_post' AND INDEX_NAME = 'idx_trade_post_invited';