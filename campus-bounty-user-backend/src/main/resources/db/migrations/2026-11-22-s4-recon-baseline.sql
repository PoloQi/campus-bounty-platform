-- ============================================================================
-- S4 · 对账基线补记（一次性脚本，可重复执行）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty
-- 前置   : 已执行 2026-11-22-s4-trust-governance.sql
-- ----------------------------------------------------------------------------
-- 为什么需要这一步：
--   改造前 wallet_log 只有一个维度，冻结/解冻/结算都没有单独记 FROZEN 账户；
--   改造后对账要求 "SUM(FROZEN 分录) == wallet.frozen"。
--   迁移时把历史行统一填了 account='AVAILABLE'，于是**迁移前就已冻结的余额
--   在分录里不存在**，对账会一直报 PARTIAL，看起来像账错了，实际是缺期初。
--
--   这个脚本为这类用户补一条 OPENING 分录，只补一次（靠 type='OPENING' 判重），
--   避免每次重跑都把差额再补一遍、把真问题盖掉。
--
-- 影响   : 只 INSERT 流水，不动余额、不动冻结额。
-- 日期   : 2026-11-22
-- ============================================================================

SET NAMES utf8mb4;

-- 目标库：如你的库名不是 campus_bounty，只改这一行
USE campus_bounty;

SELECT DATABASE() AS current_schema;

-- 补记前留痕：这两个数字在补记后应分别变成 0（见第 3 节自检）
SELECT (SELECT COUNT(*) FROM wallet w
        WHERE w.frozen <> COALESCE((SELECT SUM(l.amount) FROM wallet_log l
                                    WHERE l.user_id = w.user_id AND l.account = 'FROZEN'), 0)) AS frozen_unbalanced_before,
       (SELECT COUNT(*) FROM wallet w
        WHERE w.balance <> COALESCE((SELECT SUM(l.amount) FROM wallet_log l
                                     WHERE l.user_id = w.user_id AND l.account = 'AVAILABLE'), 0)) AS available_unbalanced_before;


-- ============================================================================
-- 1. 冻结账户期初补记
-- ============================================================================
INSERT INTO wallet_log (user_id, type, account, amount, balance_after, frozen_after, remark, created_at)
SELECT w.user_id,
       'OPENING',
       'FROZEN',
       w.frozen - COALESCE(t.total, 0),
       w.balance,
       w.frozen,
       'S4 迁移期初：冻结账户补记（此前该账户无分录）',
       NOW()
FROM wallet AS w
LEFT JOIN (
    SELECT user_id, SUM(amount) AS total
    FROM wallet_log
    WHERE account = 'FROZEN'
    GROUP BY user_id
) AS t ON t.user_id = w.user_id
WHERE w.frozen <> COALESCE(t.total, 0)
  AND NOT EXISTS (
      SELECT 1 FROM wallet_log AS l
      WHERE l.user_id = w.user_id AND l.account = 'FROZEN' AND l.type = 'OPENING'
  );


-- ============================================================================
-- 2. 可用账户期初补记
-- ============================================================================
-- 正常情况下 AVAILABLE 的分录累计本来就等于 balance（历史逻辑只在可用账户变动），
-- 这里兜的是"管理员手工改过余额""早期数据导入"这两类情况。
INSERT INTO wallet_log (user_id, type, account, amount, balance_after, frozen_after, remark, created_at)
SELECT w.user_id,
       'OPENING',
       'AVAILABLE',
       w.balance - COALESCE(t.total, 0),
       w.balance,
       w.frozen,
       'S4 迁移期初：可用账户补记（历史无对应流水）',
       NOW()
FROM wallet AS w
LEFT JOIN (
    SELECT user_id, SUM(amount) AS total
    FROM wallet_log
    WHERE account = 'AVAILABLE'
    GROUP BY user_id
) AS t ON t.user_id = w.user_id
WHERE w.balance <> COALESCE(t.total, 0)
  AND NOT EXISTS (
      SELECT 1 FROM wallet_log AS l
      WHERE l.user_id = w.user_id AND l.account = 'AVAILABLE' AND l.type = 'OPENING'
  );


-- ============================================================================
-- 3. 自检：两个数字都应为 0
-- ============================================================================
SELECT '冻结账户仍不平的户数' AS check_item, COUNT(*) AS actual, 0 AS expected,
       IF(COUNT(*) = 0, 'OK', 'FAIL') AS result
FROM wallet AS w
WHERE w.frozen <> COALESCE((SELECT SUM(l.amount) FROM wallet_log l
                            WHERE l.user_id = w.user_id AND l.account = 'FROZEN'), 0)
UNION ALL
SELECT '可用账户仍不平的户数', COUNT(*), 0, IF(COUNT(*) = 0, 'OK', 'FAIL')
FROM wallet AS w
WHERE w.balance <> COALESCE((SELECT SUM(l.amount) FROM wallet_log l
                             WHERE l.user_id = w.user_id AND l.account = 'AVAILABLE'), 0)
UNION ALL
SELECT '本次补记的期初分录数', COUNT(*), COUNT(*), 'INFO'
FROM wallet_log
WHERE type = 'OPENING' AND remark LIKE 'S4 迁移期初%';
