-- ============================================================================
-- 新单订阅 —— 数据库迁移（前向脚本）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty       (MySQL 8.0+ / InnoDB / utf8mb4)
-- 前置   : 已对当前库执行过 db/schema.sql 及 2026-11-22 ~ 2026-11-29 迁移
-- 特性   : 幂等。只新增两张订阅表与一个通知索引，不改写既有业务列。
-- 影响   : 订阅默认关闭——没有订阅行就完全静默，不会给任何存量用户新增推送。
-- 回滚   : 2026-11-29-s7-subscription-rollback.sql
-- 日期   : 2026-11-29
-- ============================================================================

SET NAMES utf8mb4;

-- 目标库：如你的库名不是 campus_bounty，只改这一行
USE campus_bounty;

SELECT DATABASE() AS current_schema;

-- ----------------------------------------------------------------------------
-- 1. 订阅条件。三项全空没有意义，由接口层拒绝；表上不设 CHECK，
--    是为了让「历史脏数据」还能被读出来而不是让迁移失败。
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_bounty_subscription (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  keyword VARCHAR(50) NULL,
  category VARCHAR(30) NULL,
  min_amount DECIMAL(10,2) NULL,
  enabled TINYINT NOT NULL DEFAULT 1,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  KEY idx_subscription_user (user_id, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='新单订阅条件：默认关闭，启用后才推送';

-- ----------------------------------------------------------------------------
-- 2. 每日汇总。超过单推上限后，一天只保留一条，避免把收件箱刷成流水账。
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_subscription_digest (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  digest_date DATE NOT NULL,
  item_count INT NOT NULL,
  notification_id BIGINT NULL,
  UNIQUE KEY uk_subscription_digest (user_id, digest_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订阅每日汇总计数';

-- ----------------------------------------------------------------------------
-- 3. 通知表索引：每日上限判断要按 (user_id, type, created_at) 计数
-- ----------------------------------------------------------------------------
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_notification'
      AND INDEX_NAME = 'idx_notification_user_type_time'
), 'DO 0', 'CREATE INDEX idx_notification_user_type_time ON t_notification (user_id, type, created_at)');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 4. 自检
-- ----------------------------------------------------------------------------
SELECT 't_bounty_subscription' AS check_item,
       IF(COUNT(*) = 1, 'OK', 'FAIL') AS result
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_bounty_subscription'
UNION ALL
SELECT 't_subscription_digest',
       IF(COUNT(*) = 1, 'OK', 'FAIL')
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_subscription_digest'
UNION ALL
SELECT 'idx_notification_user_type_time',
       IF(COUNT(*) > 0, 'OK', 'FAIL')
FROM information_schema.STATISTICS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_notification'
  AND INDEX_NAME = 'idx_notification_user_type_time';
