-- ============================================================================
-- 新单订阅 —— 数据库迁移（回滚脚本）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty       (MySQL 8.0+ / InnoDB / utf8mb4)
-- 影响   : 删除订阅两张表与新增索引；已有通知与业务数据不受影响。
-- 日期   : 2026-11-29
-- ============================================================================

SET NAMES utf8mb4;

USE campus_bounty;

SELECT DATABASE() AS current_schema;

DROP TABLE IF EXISTS t_subscription_digest;
DROP TABLE IF EXISTS t_bounty_subscription;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_notification'
      AND INDEX_NAME = 'idx_notification_user_type_time'
), 'DROP INDEX idx_notification_user_type_time ON t_notification', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SELECT 't_notification still intact' AS check_item,
       IF(COUNT(*) = 1, 'OK', 'FAIL') AS result
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_notification';
