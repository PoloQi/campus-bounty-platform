-- ============================================================================
-- 悬赏交接地址与交付统一 —— 数据库迁移（前向脚本）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty       (MySQL 8.0+ / InnoDB / utf8mb4)
-- 前置   : 已对当前库执行过 db/schema.sql 及 2026-11-22 ~ 2026-11-26 迁移
-- 特性   : 幂等。只新增地址列，不修改 t_delivery 的历史核销列——交付方式
--          合并后，mode / verify_* 仍保留在库中，但不再由应用写入或读取。
-- 影响   : 只新增列，不删除、不改写既有列定义。
-- 回滚   : 2026-11-27-bounty-address-delivery-merge-rollback.sql
-- 日期   : 2026-11-27
-- ============================================================================

SET NAMES utf8mb4;

-- 目标库：如你的库名不是 campus_bounty，只改这一行
USE campus_bounty;

SELECT DATABASE() AS current_schema;

-- ----------------------------------------------------------------------------
-- 1. t_user：个人常用地址
-- ----------------------------------------------------------------------------
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_user' AND COLUMN_NAME = 'address'
), 'DO 0', 'ALTER TABLE t_user ADD COLUMN address VARCHAR(100) NULL COMMENT ''常用地址'' AFTER contact');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 2. trade_post：悬赏交接地址（服务帖不写该列）
-- ----------------------------------------------------------------------------
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_post' AND COLUMN_NAME = 'address'
), 'DO 0', 'ALTER TABLE trade_post ADD COLUMN address VARCHAR(100) NULL COMMENT ''交接地址'' AFTER category');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 3. 自检
-- ----------------------------------------------------------------------------
SELECT 't_user.address' AS check_item,
       IF(COUNT(*) = 1, 'OK', 'FAIL') AS result
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_user' AND COLUMN_NAME = 'address'
UNION ALL
SELECT 'trade_post.address',
       IF(COUNT(*) = 1, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_post' AND COLUMN_NAME = 'address';
