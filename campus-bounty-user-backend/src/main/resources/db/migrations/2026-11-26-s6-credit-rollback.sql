-- ============================================================================
-- S6 · 评价与信用体系 —— 回滚
-- ----------------------------------------------------------------------------
-- 作用   : 撤销 2026-11-26-s6-credit.sql 建出的全部结构。
-- 特性   : 幂等。删列/删索引前先查 information_schema，重复执行不报错。
-- 日期   : 2026-11-26
-- ----------------------------------------------------------------------------
-- ⚠ 数据后果，执行前先确认：
--   1) t_credit_event 与 t_user_credit 里是**已经生效的加减分记录**，删表等于
--      销毁信用账本。删掉之后无法回答「这个人为什么是 9 分」，
--      也无法验证 12 + Σ(delta) == 当前分。若只是想重跑正向脚本，不要跑这个。
--   2) t_review 的 14 列一旦删除，星级、标签、配图、处置状态全部丢失，
--      且评价会退回「一句话」形态。S6 上线跑过之后的库不应回滚。
--   3) 本脚本只删自己建的东西：t_review 既有 6 列、t_review_appeal 之外的表、
--      S4/S5 的表与 17 条规则一律不碰，末尾有断言兜住。
-- ============================================================================

SET NAMES utf8mb4;

USE campus_bounty;

SET SESSION group_concat_max_len = 65535;

-- ----------------------------------------------------------------------------
-- 0. 预检
-- ----------------------------------------------------------------------------
SELECT DATABASE() AS current_schema;

SELECT (SELECT COUNT(*) FROM t_review)      AS review_rows,
       (SELECT COUNT(*) FROM t_review_appeal) AS review_appeal_rows,
       (SELECT COUNT(*) FROM t_credit_event)  AS credit_event_rows,
       (SELECT COUNT(*) FROM t_user_credit)   AS user_credit_rows;

-- ----------------------------------------------------------------------------
-- 1. t_review：删除 S6 新增的 14 列（一次 ALTER，减少共享库锁表次数）
-- ----------------------------------------------------------------------------
SELECT GROUP_CONCAT(CONCAT('DROP COLUMN ', d.name) ORDER BY d.pos DESC SEPARATOR ', ')
INTO @drop_cols
FROM (
    SELECT 1  AS pos, 'score' AS name
    UNION ALL SELECT 2, 'score_quality'
    UNION ALL SELECT 3, 'score_speed'
    UNION ALL SELECT 4, 'score_attitude'
    UNION ALL SELECT 5, 'tags'
    UNION ALL SELECT 6, 'images'
    UNION ALL SELECT 7, 'status'
    UNION ALL SELECT 8, 'weight'
    UNION ALL SELECT 9, 'flags'
    UNION ALL SELECT 10, 'reply'
    UNION ALL SELECT 11, 'replied_at'
    UNION ALL SELECT 12, 'reply_edit_count'
    UNION ALL SELECT 13, 'append_content'
    UNION ALL SELECT 14, 'appended_at'
) AS d
JOIN information_schema.COLUMNS AS c
    ON c.TABLE_SCHEMA = DATABASE() AND c.TABLE_NAME = 't_review' AND c.COLUMN_NAME = d.name;

SET @sql = IF(@drop_cols IS NULL, 'DO 0', CONCAT('ALTER TABLE t_review ', @drop_cols));
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(NOT EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_review' AND INDEX_NAME = 'idx_review_scoring'
), 'DO 0', 'DROP INDEX idx_review_scoring ON t_review');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 2. trade_order.due_at
-- ----------------------------------------------------------------------------
SET @sql = IF(NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_order' AND COLUMN_NAME = 'due_at'
), 'DO 0', 'ALTER TABLE trade_order DROP COLUMN due_at');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 3. 删除 S6 新表（顺序无关，三者之间没有外键）
-- ----------------------------------------------------------------------------
DROP TABLE IF EXISTS t_review_appeal;
DROP TABLE IF EXISTS t_credit_event;
DROP TABLE IF EXISTS t_user_credit;

-- ----------------------------------------------------------------------------
-- 4. t_user.credit_score 默认值还原为 S4 的 5.00
-- ----------------------------------------------------------------------------
-- 只在列存在时才动，否则 ALTER 会让脚本在这里中断。
SET @has_user_credit_col = EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_user' AND COLUMN_NAME = 'credit_score');

SET @sql = IF(@has_user_credit_col = 0, 'DO 0',
              'ALTER TABLE t_user ALTER COLUMN credit_score SET DEFAULT 5.00');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;


-- ============================================================================
-- 5. 回滚自检（以下各项应全部为 OK）
-- ============================================================================
SELECT 't_review 已无 S6 列' AS check_item,
       (SELECT COUNT(*) FROM information_schema.COLUMNS
         WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_review'
           AND COLUMN_NAME IN ('score', 'score_quality', 'score_speed', 'score_attitude', 'tags',
                               'images', 'status', 'weight', 'flags', 'reply', 'replied_at',
                               'reply_edit_count', 'append_content', 'appended_at')),
       0,
       IF((SELECT COUNT(*) FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_review'
              AND COLUMN_NAME IN ('score', 'score_quality', 'score_speed', 'score_attitude', 'tags',
                                  'images', 'status', 'weight', 'flags', 'reply', 'replied_at',
                                  'reply_edit_count', 'append_content', 'appended_at')) = 0,
          'OK', 'FAIL')

UNION ALL
SELECT 'S6 新表已删除',
       (SELECT COUNT(*) FROM information_schema.TABLES
         WHERE TABLE_SCHEMA = DATABASE()
           AND TABLE_NAME IN ('t_review_appeal', 't_credit_event', 't_user_credit')),
       0,
       IF((SELECT COUNT(*) FROM information_schema.TABLES
            WHERE TABLE_SCHEMA = DATABASE()
              AND TABLE_NAME IN ('t_review_appeal', 't_credit_event', 't_user_credit')) = 0,
          'OK', 'FAIL')

UNION ALL
SELECT 'trade_order 残留 due_at',
       (SELECT COUNT(*) FROM information_schema.COLUMNS
         WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_order' AND COLUMN_NAME = 'due_at'),
       0,
       IF((SELECT COUNT(*) FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_order' AND COLUMN_NAME = 'due_at') = 0,
          'OK', 'FAIL')

UNION ALL
SELECT 'idx_review_scoring 已移除',
       (SELECT COUNT(*) FROM information_schema.STATISTICS
         WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_review' AND INDEX_NAME = 'idx_review_scoring'),
       0,
       IF((SELECT COUNT(*) FROM information_schema.STATISTICS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_review' AND INDEX_NAME = 'idx_review_scoring') = 0,
          'OK', 'FAIL')

UNION ALL
SELECT 't_review 既有 6 列完好',
       (SELECT COUNT(*) FROM information_schema.COLUMNS
         WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_review'
           AND COLUMN_NAME IN ('id', 'order_id', 'from_user_id', 'to_user_id', 'content', 'created_at')),
       6,
       IF((SELECT COUNT(*) FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_review'
              AND COLUMN_NAME IN ('id', 'order_id', 'from_user_id', 'to_user_id', 'content', 'created_at')) = 6,
          'OK', 'FAIL');

-- 旧脚本资产必须完好：S5 的 4 张表、17 条规则、S4 的处罚与裁决载体
SELECT (SELECT COUNT(*) FROM information_schema.TABLES
         WHERE TABLE_SCHEMA = DATABASE()
           AND TABLE_NAME IN ('t_rule_catalog', 't_rule_catalog_history', 't_penalty', 't_verdict_appeal')) AS s5_tables,
       (SELECT COUNT(*) FROM t_rule_catalog) AS rule_rows,
       IF((SELECT COUNT(*) FROM t_rule_catalog) = 17, 'OK', 'FAIL') AS s5_intact;
