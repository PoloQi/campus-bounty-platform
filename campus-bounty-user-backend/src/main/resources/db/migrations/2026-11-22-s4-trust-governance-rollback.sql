-- ============================================================================
-- S4 · 信任与治理迭代 —— 回滚脚本
-- ----------------------------------------------------------------------------
-- 警告：本脚本会 **永久删除** S4 期间产生的全部业务数据
--       （充值单、交付凭证、争议案件、陪审投票、裁决单、对账结果）。
--       仅在"迁移失败需要退回旧版本"时使用；执行前先备份：
--         mysqldump -h <host> -u <user> -p campus_bounty > campus_bounty_pre_s4_rollback.sql
--
-- 说明：t_appeal 原地未动，回滚后旧代码可正常继续；
--       t_dispute_case 中的迁移行随表一起删除，不影响 t_appeal。
-- ============================================================================

SET NAMES utf8mb4;

-- 目标库：如你的库名不是 campus_bounty，只改这一行
USE campus_bounty;

SELECT DATABASE() AS current_schema;

-- ----------------------------------------------------------------------------
-- 1. 删除视图
-- ----------------------------------------------------------------------------
DROP VIEW IF EXISTS v_appeal_legacy;

-- ----------------------------------------------------------------------------
-- 2. 删除新增表（顺序无关，无外键依赖）
-- ----------------------------------------------------------------------------
DROP TABLE IF EXISTS t_juror_stat;
DROP TABLE IF EXISTS t_recon_result;
DROP TABLE IF EXISTS t_verdict;
DROP TABLE IF EXISTS t_jury_task;
DROP TABLE IF EXISTS t_case_evidence;
DROP TABLE IF EXISTS t_dispute_case;
DROP TABLE IF EXISTS t_delivery;
DROP TABLE IF EXISTS t_payment_order;

-- ----------------------------------------------------------------------------
-- 3. 删除新增索引
-- ----------------------------------------------------------------------------
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wallet_log' AND INDEX_NAME = 'idx_wallet_log_account'
), 'DROP INDEX idx_wallet_log_account ON wallet_log', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_order'
      AND INDEX_NAME = 'idx_trade_order_status_updated'
), 'DROP INDEX idx_trade_order_status_updated ON trade_order', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_user' AND INDEX_NAME = 'idx_user_jury_pool'
), 'DROP INDEX idx_user_jury_pool ON t_user', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 4. 删除新增列
-- ----------------------------------------------------------------------------
SELECT GROUP_CONCAT(CONCAT('DROP COLUMN ', d.name) ORDER BY d.pos SEPARATOR ', ')
INTO @cols
FROM (
    SELECT 1 AS pos, 'account' AS name
    UNION ALL SELECT 2, 'frozen_after'
    UNION ALL SELECT 3, 'payment_order_id'
) AS d
JOIN information_schema.COLUMNS AS c
    ON c.TABLE_SCHEMA = DATABASE() AND c.TABLE_NAME = 'wallet_log' AND c.COLUMN_NAME = d.name;

SET @sql = IF(@cols IS NULL, 'DO 0', CONCAT('ALTER TABLE wallet_log ', @cols));
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SELECT GROUP_CONCAT(CONCAT('DROP COLUMN ', d.name) ORDER BY d.pos SEPARATOR ', ')
INTO @cols
FROM (
    SELECT 1 AS pos, 'confirmed_at' AS name
    UNION ALL SELECT 2, 'after_sale_deadline'
) AS d
JOIN information_schema.COLUMNS AS c
    ON c.TABLE_SCHEMA = DATABASE() AND c.TABLE_NAME = 'trade_order' AND c.COLUMN_NAME = d.name;

SET @sql = IF(@cols IS NULL, 'DO 0', CONCAT('ALTER TABLE trade_order ', @cols));
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SELECT GROUP_CONCAT(CONCAT('DROP COLUMN ', d.name) ORDER BY d.pos SEPARATOR ', ')
INTO @cols
FROM (
    SELECT 1 AS pos, 'college' AS name
    UNION ALL SELECT 2, 'major'
    UNION ALL SELECT 3, 'grade'
    UNION ALL SELECT 4, 'verify_status'
    UNION ALL SELECT 5, 'credit_score'
) AS d
JOIN information_schema.COLUMNS AS c
    ON c.TABLE_SCHEMA = DATABASE() AND c.TABLE_NAME = 't_user' AND c.COLUMN_NAME = d.name;

SET @sql = IF(@cols IS NULL, 'DO 0', CONCAT('ALTER TABLE t_user ', @cols));
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 5. 回滚自检：全部应为 0
-- ----------------------------------------------------------------------------
SELECT '残留新表' AS check_item, COUNT(*) AS should_be_zero
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME IN ('t_payment_order', 't_delivery', 't_dispute_case', 't_case_evidence',
                     't_jury_task', 't_verdict', 't_recon_result', 't_juror_stat')
UNION ALL
SELECT '残留新列', COUNT(*)
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE()
  AND ((TABLE_NAME = 'wallet_log'   AND COLUMN_NAME IN ('account', 'frozen_after', 'payment_order_id'))
    OR (TABLE_NAME = 'trade_order'  AND COLUMN_NAME IN ('confirmed_at', 'after_sale_deadline'))
    OR (TABLE_NAME = 't_user'       AND COLUMN_NAME IN ('college', 'major', 'grade', 'verify_status', 'credit_score')))
UNION ALL
SELECT '残留视图（t_appeal 数据未受影响）', COUNT(*)
FROM information_schema.VIEWS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'v_appeal_legacy';
