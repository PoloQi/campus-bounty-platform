-- ============================================================================
-- S5 · 判责体系迭代 —— 前向补充迁移
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty       (MySQL 8.0+ / InnoDB / utf8mb4)
-- 前置   : 已执行 2026-11-22-s5-liability.sql
-- 特性   : 幂等。加列/加索引前先查 information_schema，重复执行不报错、不改数据。
-- 影响   : 只新增列与索引；不删除、不改写既有列定义，也不动旧脚本已建的表结构。
-- 回滚   : 2026-11-24-s5-followup-rollback.sql
-- 日期   : 2026-11-24
-- ----------------------------------------------------------------------------
-- 为什么单独补一份而不是改 2026-11-22-s5-liability.sql：
--   那份脚本可能已在生产执行。改写已发出的迁移会让人无法判断线上到底跑了哪个
--   版本，也无法回答「这张表的列是哪个脚本建的」。前向增量是唯一可追溯的做法。
--
-- 本次补三类东西，都是新代码需要而旧脚本没建的：
--   1) t_penalty.order_id        追偿要按订单找买家，否则只能绕 case 反查；
--   2) trade_order.refunded_amount  售后累计实际退款，判定 COMPLETED / REFUNDED；
--   3) idx_appeal_case_applicant    服务层按「案件 + 申请人」限一次，需要走索引。
--
-- 说明：新增列一律追加在表尾，不写 AFTER。
--   列顺序对 JPA 映射和前端无影响，而 AFTER 会额外要求旧脚本的某个列一定存在
--   （例如 cancel_penalty），一旦生产漏跑其中一段，整条 ALTER 会直接失败。
-- ============================================================================

SET NAMES utf8mb4;

-- 目标库：如你的库名不是 campus_bounty，只改这一行
USE campus_bounty;

-- ----------------------------------------------------------------------------
-- 0. 预检：S5 旧脚本必须已落库，否则这些增量无处挂载
-- ----------------------------------------------------------------------------
SELECT DATABASE() AS current_schema;

SET @s5_tables = (
    SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME IN ('t_penalty', 't_verdict_appeal', 'trade_order')
);

SELECT @s5_tables AS found_s5_tables,
       IF(@s5_tables = 3,
          'OK：S5 载体齐全，可以继续',
          'WARN：缺少 S5 表，请先执行 2026-11-22-s5-liability.sql') AS precheck;

-- 迁移前留痕：执行完与末尾自检对照
SELECT (SELECT COUNT(*) FROM t_penalty)        AS penalty_before,
       (SELECT COUNT(*) FROM t_verdict_appeal) AS appeal_before,
       (SELECT COUNT(*) FROM trade_order)      AS order_before;


-- ============================================================================
-- 1. t_penalty：追偿定位到订单
-- ============================================================================
-- 追偿的入参是「罚谁多少钱」，而实际扣款要落到某个买家/卖家的钱包。
-- 记下 order_id 后，服务层按订单就能直接定出收款方，不必再回查 t_dispute_case。
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_penalty' AND COLUMN_NAME = 'order_id'
), 'DO 0',
   'ALTER TABLE t_penalty ADD COLUMN order_id BIGINT NULL COMMENT ''关联订单，追偿按订单定收款方''');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- 追偿队列按「欠款状态 + id」翻页，扣款时按 order_id 找同订单的欠款，故建 (order_id, id)
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_penalty'
      AND INDEX_NAME = 'idx_penalty_order'
), 'DO 0', 'CREATE INDEX idx_penalty_order ON t_penalty (order_id, id)');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;


-- ============================================================================
-- 2. trade_order：售后累计实际退款
-- ============================================================================
-- 售后可能分次追索（卖家余额不足时先退一部分），所以需要累计值：
--   refunded_amount == amount          -> REFUNDED（钱退完了）
--   refunded_amount <  amount          -> COMPLETED（订单仍算成交，差额记 t_penalty）
-- 精度对齐 cancel_penalty 的 DECIMAL(30,2)（钱包口径），不用 amount 的 (10,2)。
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_order' AND COLUMN_NAME = 'refunded_amount'
), 'DO 0',
   'ALTER TABLE trade_order ADD COLUMN refunded_amount DECIMAL(30, 2) NOT NULL DEFAULT 0.00 COMMENT ''售后累计实际退款，判定 COMPLETED / REFUNDED''');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;


-- ============================================================================
-- 3. t_verdict_appeal：「案件 + 申请人」限一次的查询索引
-- ============================================================================
-- 唯一键 uk_verdict_appeal(verdict_id, applicant_id) 挡不住重复申请：
-- 改判后新裁决有新 verdict_id，同一人可以对同一案件再申请一次。
-- 服务层因此用 countByCaseIdAndApplicantId 兜底，这条查询需要索引。
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_verdict_appeal'
      AND INDEX_NAME = 'idx_appeal_case_applicant'
), 'DO 0', 'CREATE INDEX idx_appeal_case_applicant ON t_verdict_appeal (case_id, applicant_id)');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;


-- ============================================================================
-- 4. 迁移自检（三项应全部为 OK）
-- ============================================================================
-- 注意：复合索引在 information_schema.STATISTICS 里是「一列一行」，
--       COUNT(*) 会得到 2 而不是 1，所以判存在只能用 EXISTS / > 0。
SET @has_penalty_order_col = (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_penalty' AND COLUMN_NAME = 'order_id');
SET @has_penalty_order_idx = (
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_penalty' AND INDEX_NAME = 'idx_penalty_order');
SET @has_order_refunded_col = (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_order' AND COLUMN_NAME = 'refunded_amount');
SET @has_appeal_case_idx = (
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_verdict_appeal'
      AND INDEX_NAME = 'idx_appeal_case_applicant');

SELECT 't_penalty：order_id + idx_penalty_order' AS check_item,
       IF(@has_penalty_order_col > 0, 1, 0) + IF(@has_penalty_order_idx > 0, 1, 0) AS actual,
       2 AS expected,
       IF(@has_penalty_order_col > 0 AND @has_penalty_order_idx > 0, 'OK', 'FAIL') AS result
UNION ALL
SELECT 'trade_order.refunded_amount',
       IF(@has_order_refunded_col > 0, 1, 0),
       1,
       IF(@has_order_refunded_col > 0, 'OK', 'FAIL')
UNION ALL
SELECT 'idx_appeal_case_applicant (case_id, applicant_id)',
       IF(@has_appeal_case_idx > 0, 1, 0),
       1,
       IF(@has_appeal_case_idx > 0, 'OK', 'FAIL');

-- 数据自洽：新列默认 0，不应出现负数或超出订单金额的行
SELECT COUNT(*) AS invalid_refunded_rows
FROM trade_order
WHERE refunded_amount < 0 OR refunded_amount > amount;

-- 旧脚本资产未被改动：4 张表仍在、17 条规则仍在
SELECT (SELECT COUNT(*) FROM information_schema.TABLES
         WHERE TABLE_SCHEMA = DATABASE()
           AND TABLE_NAME IN ('t_rule_catalog', 't_rule_catalog_history', 't_penalty', 't_verdict_appeal')) AS s5_tables,
       (SELECT COUNT(*) FROM t_rule_catalog) AS rule_rows;
