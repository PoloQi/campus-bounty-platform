-- ============================================================================
-- 技能服务：交易方式 + 店铺封面（回滚脚本）
-- ----------------------------------------------------------------------------
-- 警告：会删除 billing_mode 与 cover_url 两列的数据。执行前请确认已备份。
-- 幂等：列不存在时跳过。
-- ============================================================================

SET NAMES utf8mb4;
USE campus_bounty;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'trade_post'
      AND COLUMN_NAME = 'billing_mode'
), 'ALTER TABLE trade_post DROP COLUMN billing_mode', 'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 't_service_provider'
      AND COLUMN_NAME = 'cover_url'
), 'ALTER TABLE t_service_provider DROP COLUMN cover_url', 'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
