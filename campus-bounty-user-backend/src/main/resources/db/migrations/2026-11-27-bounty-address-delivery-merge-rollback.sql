-- ============================================================================
-- 悬赏交接地址与交付统一 —— 数据库迁移（回滚脚本）
-- ----------------------------------------------------------------------------
-- 说明：只删除本次新增的两个 address 列。t_delivery 与其 mode / verify_*
--       历史列不是本次创建的，回滚时保持原样。
-- ============================================================================

SET NAMES utf8mb4;

USE campus_bounty;

-- ----------------------------------------------------------------------------
-- 1. 删除 trade_post.address
-- ----------------------------------------------------------------------------
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_post' AND COLUMN_NAME = 'address'
), 'ALTER TABLE trade_post DROP COLUMN address', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 2. 删除 t_user.address
-- ----------------------------------------------------------------------------
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_user' AND COLUMN_NAME = 'address'
), 'ALTER TABLE t_user DROP COLUMN address', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 3. 自检：t_delivery 仍是完整的历史结构
-- ----------------------------------------------------------------------------
SELECT 't_delivery still intact' AS check_item,
       IF(COUNT(*) = 1, 'OK', 'FAIL') AS result
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_delivery';
