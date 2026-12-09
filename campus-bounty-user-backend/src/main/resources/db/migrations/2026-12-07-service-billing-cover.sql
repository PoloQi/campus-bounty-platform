-- ============================================================================
-- 技能服务：交易方式 + 店铺封面（前向脚本）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty (MySQL 8.0+ / InnoDB / utf8mb4)
-- 前置   : 已执行 2026-12-01-service-provider.sql
-- 特性   : 幂等。只新增两列并回填存量 SERVICE 的默认交易方式。
-- 回滚   : 2026-12-07-service-billing-cover-rollback.sql
-- 日期   : 2026-12-07
-- ============================================================================

SET NAMES utf8mb4;
USE campus_bounty;

SELECT DATABASE() AS current_schema;

-- 1. trade_post.billing_mode：SERVICE 为 DIRECT/FIXED_SLOT/HOURLY_SLOT，BOUNTY 为 NULL
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'trade_post'
      AND COLUMN_NAME = 'billing_mode'
), 'SELECT 1', 'ALTER TABLE trade_post ADD COLUMN billing_mode VARCHAR(16) NULL');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 2. t_service_provider.cover_url：只存 /uploads/ 相对路径，NULL 使用默认封面
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 't_service_provider'
      AND COLUMN_NAME = 'cover_url'
), 'SELECT 1', 'ALTER TABLE t_service_provider ADD COLUMN cover_url VARCHAR(200) NULL');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 3. 存量服务全部按原「预约固定价」处理；悬赏保持 NULL
UPDATE trade_post
SET billing_mode = 'FIXED_SLOT'
WHERE type = 'SERVICE'
  AND billing_mode IS NULL;

-- 4. 自检
SELECT 'trade_post.billing_mode' AS check_item,
       IF(COUNT(*) = 1, 'OK', 'FAIL') AS result
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME = 'trade_post'
  AND COLUMN_NAME = 'billing_mode'
UNION ALL
SELECT 't_service_provider.cover_url',
       IF(COUNT(*) = 1, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME = 't_service_provider'
  AND COLUMN_NAME = 'cover_url'
UNION ALL
SELECT 'service_billing_backfill',
       IF(COUNT(*) = 0, 'OK', 'FAIL')
FROM trade_post
WHERE type = 'SERVICE'
  AND billing_mode IS NULL;
