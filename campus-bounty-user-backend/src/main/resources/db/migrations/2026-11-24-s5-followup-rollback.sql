-- ============================================================================
-- S5 · 判责体系迭代 —— 前向补充迁移的回滚
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty
-- 作用   : 只撤销 2026-11-24-s5-followup.sql 的增量
-- ----------------------------------------------------------------------------
-- ⚠️ 会丢失数据：
--    trade_order.refunded_amount 一删，售后已退金额无法还原，
--    已判定 REFUNDED 的订单会失去判断依据。正式环境请先备份：
--      mysqldump -h<host> -u<user> -p campus_bounty trade_order > s5_followup_order_backup.sql
-- 边界   : 不删除 2026-11-22-s5-liability.sql 建的 4 张表与 17 条规则，
--          那是另一份脚本的资产，回滚它请用对应的 -rollback.sql。
-- 特性   : 幂等，可重复执行。
-- 日期   : 2026-11-24
-- ============================================================================

SET NAMES utf8mb4;

-- 目标库：如你的库名不是 campus_bounty，只改这一行
USE campus_bounty;

SELECT DATABASE() AS current_schema;


-- ============================================================================
-- 1. 索引（先于列，避免删列时索引连带消失导致行为不可预期）
-- ============================================================================
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_verdict_appeal'
      AND INDEX_NAME = 'idx_appeal_case_applicant'
), 'DROP INDEX idx_appeal_case_applicant ON t_verdict_appeal', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_penalty'
      AND INDEX_NAME = 'idx_penalty_order'
), 'DROP INDEX idx_penalty_order ON t_penalty', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;


-- ============================================================================
-- 2. 新增列
-- ============================================================================
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_penalty' AND COLUMN_NAME = 'order_id'
), 'ALTER TABLE t_penalty DROP COLUMN order_id', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_order' AND COLUMN_NAME = 'refunded_amount'
), 'ALTER TABLE trade_order DROP COLUMN refunded_amount', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;


-- ============================================================================
-- 3. 回滚自检（三项应全部为 OK）
-- ============================================================================
SELECT 't_penalty 残留 order_id' AS check_item,
       (SELECT COUNT(*) FROM information_schema.COLUMNS
         WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_penalty' AND COLUMN_NAME = 'order_id') AS actual,
       0 AS expected,
       IF((SELECT COUNT(*) FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_penalty' AND COLUMN_NAME = 'order_id') = 0,
          'OK', 'FAIL') AS result
UNION ALL
SELECT 'trade_order 残留 refunded_amount',
       (SELECT COUNT(*) FROM information_schema.COLUMNS
         WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_order' AND COLUMN_NAME = 'refunded_amount'),
       0,
       IF((SELECT COUNT(*) FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_order' AND COLUMN_NAME = 'refunded_amount') = 0,
          'OK', 'FAIL')
UNION ALL
SELECT '索引已移除（idx_penalty_order / idx_appeal_case_applicant）',
       (SELECT COUNT(*) FROM information_schema.STATISTICS
         WHERE TABLE_SCHEMA = DATABASE()
           AND ((TABLE_NAME = 't_penalty' AND INDEX_NAME = 'idx_penalty_order')
             OR (TABLE_NAME = 't_verdict_appeal' AND INDEX_NAME = 'idx_appeal_case_applicant'))),
       0,
       IF((SELECT COUNT(*) FROM information_schema.STATISTICS
            WHERE TABLE_SCHEMA = DATABASE()
              AND ((TABLE_NAME = 't_penalty' AND INDEX_NAME = 'idx_penalty_order')
                OR (TABLE_NAME = 't_verdict_appeal' AND INDEX_NAME = 'idx_appeal_case_applicant'))) = 0,
          'OK', 'FAIL');

-- 旧脚本资产必须完好：4 张表、17 条规则
SELECT (SELECT COUNT(*) FROM information_schema.TABLES
         WHERE TABLE_SCHEMA = DATABASE()
           AND TABLE_NAME IN ('t_rule_catalog', 't_rule_catalog_history', 't_penalty', 't_verdict_appeal')) AS s5_tables,
       (SELECT COUNT(*) FROM t_rule_catalog) AS rule_rows;
