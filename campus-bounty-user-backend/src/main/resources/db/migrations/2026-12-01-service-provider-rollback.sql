-- ============================================================================
-- 校内服务者店铺 —— 数据库迁移（回滚脚本）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty       (MySQL 8.0+ / InnoDB / utf8mb4)
-- 影响   : 只删除本迁移新增的两张表。不改动 trade_post / trade_order / 钱包数据。
--          回滚后服务帖仍在，只是不再有档期与认证，历史订单不受影响。
-- 日期   : 2026-12-01
-- ============================================================================

SET NAMES utf8mb4;

USE campus_bounty;

SELECT DATABASE() AS current_schema;

-- ----------------------------------------------------------------------------
-- 1. 先删档期（引用服务者与帖子），再删服务者
-- ----------------------------------------------------------------------------
DROP TABLE IF EXISTS t_service_slot;
DROP TABLE IF EXISTS t_service_provider;

-- ----------------------------------------------------------------------------
-- 2. 自检：两张表已不在，业务主表仍在
-- ----------------------------------------------------------------------------
SELECT 't_service_provider removed' AS check_item,
       IF(COUNT(*) = 0, 'OK', 'FAIL') AS result
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_service_provider'
UNION ALL
SELECT 't_service_slot removed',
       IF(COUNT(*) = 0, 'OK', 'FAIL')
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_service_slot'
UNION ALL
SELECT 'trade_post still intact',
       IF(COUNT(*) = 1, 'OK', 'FAIL')
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_post';
