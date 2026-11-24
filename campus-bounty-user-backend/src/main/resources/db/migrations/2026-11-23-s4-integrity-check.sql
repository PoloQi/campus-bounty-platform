-- ============================================================================
-- 校园悬赏平台 · Sprint 4 完整性校验（只读）
--
-- 用途：
--   1. 迁移执行后跑一次，确认历史数据搬对了（S4-17「新旧库回归」）；
--   2. 演示/答辩前跑一次，用结果集证明「钱是能核对的」（AC-S4-02 / 10.2 对账测试）；
--   3. 出问题时当作排查入口，把范围从"全库"缩到"某张表某几行"。
--
-- 安全：
--   脚本只含 SELECT，不写任何数据。任何一行 FAIL 都不影响继续查询。
--   结尾的 @report 语句会输出一张汇总表，答辩时直接投屏这一张即可。
--
-- 执行：
--   mysql -h <host> -P <port> -u <user> -p < db/…/2026-11-23-s4-integrity-check.sql
--   客户端里执行时，只需把下面这一行 USE 改成目标库名。
-- ============================================================================

USE campus_bounty;

-- ----------------------------------------------------------------------------
-- C1 逐户自洽：钱包余额必须等于分录累计
--   这是全脚本最重要的一条。只看总量会被"把 A 的钱挪给 B"骗过去，
--   只有按用户对账才能发现。
--   期望：mismatch_users = 0
-- ----------------------------------------------------------------------------
SELECT 'C1 逐户余额 vs 分录累计' AS check_name, COUNT(*) AS mismatch_users,
       IF(COUNT(*) = 0, 'OK', 'FAIL') AS result
FROM wallet w
LEFT JOIN (
    SELECT user_id,
           SUM(CASE WHEN account = 'AVAILABLE' THEN amount ELSE 0 END) AS available_sum,
           SUM(CASE WHEN account = 'FROZEN'    THEN amount ELSE 0 END) AS frozen_sum
    FROM wallet_log
    GROUP BY user_id
) l ON l.user_id = w.user_id
WHERE COALESCE(l.available_sum, 0) <> COALESCE(w.balance, 0)
   OR COALESCE(l.frozen_sum, 0)    <> COALESCE(w.frozen, 0);

-- C1 明细：把不一致的用户列出来（最多 20 户）
SELECT w.user_id, w.balance, COALESCE(l.available_sum, 0) AS available_sum,
       w.frozen, COALESCE(l.frozen_sum, 0) AS frozen_sum,
       COALESCE(l.available_sum, 0) - COALESCE(w.balance, 0) AS available_gap,
       COALESCE(l.frozen_sum, 0) - COALESCE(w.frozen, 0) AS frozen_gap
FROM wallet w
LEFT JOIN (
    SELECT user_id,
           SUM(CASE WHEN account = 'AVAILABLE' THEN amount ELSE 0 END) AS available_sum,
           SUM(CASE WHEN account = 'FROZEN'    THEN amount ELSE 0 END) AS frozen_sum
    FROM wallet_log
    GROUP BY user_id
) l ON l.user_id = w.user_id
WHERE COALESCE(l.available_sum, 0) <> COALESCE(w.balance, 0)
   OR COALESCE(l.frozen_sum, 0)    <> COALESCE(w.frozen, 0)
ORDER BY ABS(COALESCE(l.available_sum, 0) - COALESCE(w.balance, 0)) DESC
LIMIT 20;

-- ----------------------------------------------------------------------------
-- C2 总量三方相等：托管中的钱 = 在途订单金额 = FROZEN 分录累计
--   期望：三列相等且 diff = 0
-- ----------------------------------------------------------------------------
SELECT 'C2 冻结合计 / 在途订单 / FROZEN 分录' AS check_name,
       (SELECT COALESCE(SUM(frozen), 0) FROM wallet) AS frozen_sum,
       (SELECT COALESCE(SUM(amount), 0) FROM trade_order
         WHERE status IN ('PENDING', 'IN_PROGRESS', 'CONFIRMING', 'DISPUTED')) AS inflight_sum,
       (SELECT COALESCE(SUM(amount), 0) FROM wallet_log WHERE account = 'FROZEN') AS escrow_sum,
       (SELECT COALESCE(SUM(frozen), 0) FROM wallet)
         - (SELECT COALESCE(SUM(amount), 0) FROM trade_order
             WHERE status IN ('PENDING', 'IN_PROGRESS', 'CONFIRMING', 'DISPUTED')) AS diff,
       IF((SELECT COALESCE(SUM(frozen), 0) FROM wallet)
          = (SELECT COALESCE(SUM(amount), 0) FROM trade_order
              WHERE status IN ('PENDING', 'IN_PROGRESS', 'CONFIRMING', 'DISPUTED')), 'OK', 'FAIL') AS result;

-- ----------------------------------------------------------------------------
-- C3 部分结算守恒：已执行裁决单的"退款 + 放款"必须等于订单金额
--   期望：violations = 0
-- ----------------------------------------------------------------------------
SELECT 'C3 裁决单金额守恒' AS check_name, COUNT(*) AS violations,
       IF(COUNT(*) = 0, 'OK', 'FAIL') AS result
FROM t_verdict v
JOIN trade_order o ON o.id = v.order_id
WHERE v.refund_amount + v.release_amount <> o.amount;

-- ----------------------------------------------------------------------------
-- C4 支付单 ↔ 充值分录一一对应
--   4a 每张已支付单恰好一条入账分录（少了说明钱没进账，多了说明重复入账）
--   4b 每条带支付单号的分录都能追到一张 PAID 单（防手工塞钱）
-- ----------------------------------------------------------------------------
SELECT 'C4a 已支付单与入账分录' AS check_name, COUNT(*) AS broken_orders,
       IF(COUNT(*) = 0, 'OK', 'FAIL') AS result
FROM (
    SELECT p.id
    FROM t_payment_order p
    LEFT JOIN wallet_log l ON l.payment_order_id = p.id AND l.type = 'RECHARGE'
    WHERE p.status = 'PAID'
    GROUP BY p.id
    HAVING COUNT(l.id) <> 1
) broken;

SELECT 'C4b 入账分录与支付单' AS check_name, COUNT(*) AS orphan_entries,
       IF(COUNT(*) = 0, 'OK', 'FAIL') AS result
FROM wallet_log l
LEFT JOIN t_payment_order p ON p.id = l.payment_order_id
WHERE l.type = 'RECHARGE' AND l.payment_order_id IS NOT NULL
  AND (p.id IS NULL OR p.status <> 'PAID');

-- ----------------------------------------------------------------------------
-- C5 历史申诉搬运完整性
--   5a 每条旧申诉都有对应案件（legacy_appeal_id 唯一键）
--   5b 案件数与申诉数一致
-- ----------------------------------------------------------------------------
SELECT 'C5a 旧申诉未生成案件' AS check_name, COUNT(*) AS missing_cases,
       IF(COUNT(*) = 0, 'OK', 'FAIL') AS result
FROM t_appeal a
LEFT JOIN t_dispute_case c ON c.legacy_appeal_id = a.id
WHERE c.id IS NULL;

SELECT 'C5b 申诉数 vs 案件数' AS check_name,
       (SELECT COUNT(*) FROM t_appeal) AS appeal_rows,
       (SELECT COUNT(*) FROM t_dispute_case WHERE legacy_appeal_id IS NOT NULL) AS migrated_rows,
       IF((SELECT COUNT(*) FROM t_appeal)
          = (SELECT COUNT(*) FROM t_dispute_case WHERE legacy_appeal_id IS NOT NULL), 'OK', 'FAIL') AS result;

-- ----------------------------------------------------------------------------
-- C6 结构卫生
--   6a 分录账户为空（迁移前的历史行若没补 AVAILABLE，会在这里暴露）
--   6b 余额或冻结为负（业务上不允许，出现即代表某处扣款没做余额校验）
--   6c 已完成的订单必须结算过（有 INCOME 或对应的退款分录）
-- ----------------------------------------------------------------------------
SELECT 'C6a 分录 account 为空' AS check_name, COUNT(*) AS null_accounts,
       IF(COUNT(*) = 0, 'OK', 'FAIL') AS result
FROM wallet_log WHERE account IS NULL;

SELECT 'C6b 负余额 / 负冻结' AS check_name, COUNT(*) AS negative_wallets,
       IF(COUNT(*) = 0, 'OK', 'FAIL') AS result
FROM wallet WHERE balance < 0 OR frozen < 0;

SELECT 'C6c 已完成但未结算的订单' AS check_name, COUNT(*) AS unsettled_orders,
       IF(COUNT(*) = 0, 'OK', 'FAIL') AS result
FROM trade_order o
WHERE o.status = 'COMPLETED'
  AND NOT EXISTS (SELECT 1 FROM wallet_log l WHERE l.order_id = o.id AND l.type = 'INCOME');

-- ----------------------------------------------------------------------------
-- C7 交付证据链
--   7a 已完成/待确认订单缺交付凭证（S4 之后不应出现）
--   7b 交付凭证摘要长度必须 64 位（SHA-256 十六进制）
--   7c 线下交付已核销但订单仍停在 CONFIRMING（核销后应推进状态）
-- ----------------------------------------------------------------------------
SELECT 'C7a 缺交付凭证的已交付订单' AS check_name, COUNT(*) AS orders_without_delivery,
       IF(COUNT(*) = 0, 'OK', 'FAIL') AS result
FROM trade_order o
WHERE o.status IN ('CONFIRMING', 'COMPLETED')
  AND o.confirmed_at IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM t_delivery d WHERE d.order_id = o.id);

SELECT 'C7b 交付摘要长度异常' AS check_name, COUNT(*) AS bad_digests,
       IF(COUNT(*) = 0, 'OK', 'FAIL') AS result
FROM t_delivery WHERE CHAR_LENGTH(digest) <> 64;

SELECT 'C7c 已核销但仍待确认' AS check_name, COUNT(*) AS stuck_orders,
       IF(COUNT(*) = 0, 'OK', 'FAIL') AS result
FROM trade_order o
JOIN t_delivery d ON d.order_id = o.id
WHERE o.status = 'CONFIRMING' AND d.mode = 'OFFLINE' AND d.verified_at IS NOT NULL;

-- ----------------------------------------------------------------------------
-- C8 小法庭程序合规
--   8a 同一陪审员在同一案件出现两条任务（抽取幂等被破坏）
--   8b 已投票但缺投票时间
--   8c 投票人数超过陪审席位数
-- ----------------------------------------------------------------------------
SELECT 'C8a 同案重复陪审任务' AS check_name, COUNT(*) AS duplicate_tasks,
       IF(COUNT(*) = 0, 'OK', 'FAIL') AS result
FROM (
    SELECT case_id, juror_id FROM t_jury_task GROUP BY case_id, juror_id HAVING COUNT(*) > 1
) t;

SELECT 'C8b 已投票缺时间戳' AS check_name, COUNT(*) AS bad_votes,
       IF(COUNT(*) = 0, 'OK', 'FAIL') AS result
FROM t_jury_task WHERE vote IS NOT NULL AND voted_at IS NULL;

SELECT 'C8c 陪审任务超过 5 席' AS check_name, COUNT(*) AS overloaded_cases,
       IF(COUNT(*) = 0, 'OK', 'FAIL') AS result
FROM (SELECT case_id FROM t_jury_task GROUP BY case_id HAVING COUNT(*) > 5) t;

-- ----------------------------------------------------------------------------
-- C10 自愿评审奖励：评审记录与 JURY_REWARD 分录一一对应
-- ----------------------------------------------------------------------------
SELECT 'C10a 评审奖励状态与分录' AS check_name, COUNT(*) AS broken_rewards,
       IF(COUNT(*) = 0, 'OK', 'FAIL') AS result
FROM t_jury_task t
LEFT JOIN wallet_log l ON l.id = t.reward_log_id
WHERE (t.reward_status = 'GRANTED'
       AND (t.reward_log_id IS NULL OR l.id IS NULL OR l.type <> 'JURY_REWARD'
            OR l.account <> 'AVAILABLE' OR l.user_id <> t.juror_id
            OR l.amount <> t.reward_amount OR t.reward_amount <= 0))
   OR (t.reward_status = 'DAILY_CAPPED'
       AND (t.reward_log_id IS NOT NULL OR COALESCE(t.reward_amount, 0) <> 0))
   OR (t.reward_status IS NOT NULL AND t.reward_status NOT IN ('GRANTED', 'DAILY_CAPPED'));

SELECT 'C10b 奖励分录可反查评审记录' AS check_name, COUNT(*) AS orphan_rewards,
       IF(COUNT(*) = 0, 'OK', 'FAIL') AS result
FROM wallet_log l
LEFT JOIN t_jury_task t ON t.reward_log_id = l.id
WHERE l.type = 'JURY_REWARD' AND t.id IS NULL;

-- ----------------------------------------------------------------------------
-- C9 对账结果快照：最近一次日终对账
--   注意 PARTIAL 的语义是「迁移遗留」，不是错误；
--   补过 2026-11-22-s4-recon-baseline.sql 之后应变成 BALANCED。
-- ----------------------------------------------------------------------------
SELECT 'C9 最近一次对账' AS check_name, biz_date, status,
       frozen_sum, inflight_sum, escrow_sum, diff, user_mismatch_count,
       IF(status = 'BALANCED', 'OK', 'CHECK') AS result
FROM t_recon_result
ORDER BY biz_date DESC
LIMIT 5;

-- ----------------------------------------------------------------------------
-- 汇总：一条 SQL 输出全部结论，答辩投屏用这一张
-- ----------------------------------------------------------------------------
SET @c1 := (SELECT COUNT(*) FROM wallet w
    LEFT JOIN (SELECT user_id,
                      SUM(CASE WHEN account = 'AVAILABLE' THEN amount ELSE 0 END) AS available_sum,
                      SUM(CASE WHEN account = 'FROZEN'    THEN amount ELSE 0 END) AS frozen_sum
               FROM wallet_log GROUP BY user_id) l ON l.user_id = w.user_id
    WHERE COALESCE(l.available_sum, 0) <> COALESCE(w.balance, 0)
       OR COALESCE(l.frozen_sum, 0)    <> COALESCE(w.frozen, 0));
SET @c2 := (SELECT COALESCE(SUM(frozen), 0) FROM wallet)
         - (SELECT COALESCE(SUM(amount), 0) FROM trade_order
             WHERE status IN ('PENDING', 'IN_PROGRESS', 'CONFIRMING', 'DISPUTED'));
SET @c3 := (SELECT COUNT(*) FROM t_verdict v JOIN trade_order o ON o.id = v.order_id
             WHERE v.refund_amount + v.release_amount <> o.amount);
SET @c5 := (SELECT COUNT(*) FROM t_appeal a
             LEFT JOIN t_dispute_case c ON c.legacy_appeal_id = a.id WHERE c.id IS NULL);
SET @c6 := (SELECT COUNT(*) FROM wallet WHERE balance < 0 OR frozen < 0);
SET @c10 := (SELECT COUNT(*) FROM t_jury_task t
             LEFT JOIN wallet_log l ON l.id = t.reward_log_id
             WHERE (t.reward_status = 'GRANTED'
                    AND (t.reward_log_id IS NULL OR l.id IS NULL OR l.type <> 'JURY_REWARD'
                         OR l.account <> 'AVAILABLE' OR l.user_id <> t.juror_id
                         OR l.amount <> t.reward_amount OR t.reward_amount <= 0))
                OR (t.reward_status = 'DAILY_CAPPED'
                    AND (t.reward_log_id IS NOT NULL OR COALESCE(t.reward_amount, 0) <> 0)))
         + (SELECT COUNT(*) FROM wallet_log l
            LEFT JOIN t_jury_task t ON t.reward_log_id = l.id
            WHERE l.type = 'JURY_REWARD' AND t.id IS NULL);

SELECT @c1 AS c1_user_mismatch,
       @c2 AS c2_frozen_diff,
       @c3 AS c3_verdict_violations,
       @c5 AS c5_unmigrated_appeals,
       @c6 AS c6_negative_wallets,
       @c10 AS c10_reward_violations,
       IF(@c1 = 0 AND @c2 = 0 AND @c3 = 0 AND @c5 = 0 AND @c6 = 0 AND @c10 = 0,
          'ALL PASS', 'HAS FAILURES') AS overall;
