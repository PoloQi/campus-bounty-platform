-- ============================================================================
-- 校园悬赏平台 · Sprint 4 演示数据清理
--
-- 用途：答辩/演示结束后，把 DemoDataSeeder 种下的数据全部抹掉，
--       让库回到演示前的状态，且不破坏双分录自洽。
--
-- 前置：先停掉后端服务（避免播种器并发写），再执行本脚本。
-- 安全：只删 username 以 demo_ 开头的账号及其名下数据，其余数据一行不动。
-- 执行后建议立刻跑一次 2026-11-23-s4-integrity-check.sql 确认 overall = ALL PASS。
--
-- 客户端执行时，只需把下面这一行 USE 改成目标库名。
-- ============================================================================

USE campus_bounty;

START TRANSACTION;

-- 待清理用户清单。临时表避免在每条 DELETE 里重复跑同样的子查询。
CREATE TEMPORARY TABLE tmp_demo_user (id BIGINT PRIMARY KEY);
INSERT INTO tmp_demo_user (id)
SELECT id FROM t_user WHERE username LIKE 'demo\_%';

CREATE TEMPORARY TABLE tmp_demo_order (id BIGINT PRIMARY KEY);
INSERT INTO tmp_demo_order (id)
SELECT id FROM trade_order
WHERE buyer_id IN (SELECT id FROM tmp_demo_user)
   OR seller_id IN (SELECT id FROM tmp_demo_user);

CREATE TEMPORARY TABLE tmp_demo_case (id BIGINT PRIMARY KEY);
INSERT INTO tmp_demo_case (id)
SELECT id FROM t_dispute_case
WHERE order_id IN (SELECT id FROM tmp_demo_order)
   OR appellant_id IN (SELECT id FROM tmp_demo_user)
   OR respondent_id IN (SELECT id FROM tmp_demo_user);

-- 1. 小法庭：任务 -> 证据 -> 裁决单 -> 案件（先子后父）
DELETE FROM t_jury_task
WHERE case_id IN (SELECT id FROM tmp_demo_case)
   OR juror_id IN (SELECT id FROM tmp_demo_user);

DELETE FROM t_case_evidence WHERE case_id IN (SELECT id FROM tmp_demo_case);
DELETE FROM t_verdict WHERE case_id IN (SELECT id FROM tmp_demo_case);
DELETE FROM t_dispute_case WHERE id IN (SELECT id FROM tmp_demo_case);

-- 2. 证据链与资金流水
DELETE FROM t_delivery WHERE order_id IN (SELECT id FROM tmp_demo_order);
DELETE FROM wallet_log
WHERE user_id IN (SELECT id FROM tmp_demo_user)
   OR order_id IN (SELECT id FROM tmp_demo_order)
   OR payment_order_id IN (SELECT id FROM t_payment_order WHERE user_id IN (SELECT id FROM tmp_demo_user));

-- 3. 演示过程中可能产生的互动数据（私信、通知、评价）
DELETE FROM t_message
WHERE from_id IN (SELECT id FROM tmp_demo_user)
   OR to_id IN (SELECT id FROM tmp_demo_user);
DELETE FROM t_notification WHERE user_id IN (SELECT id FROM tmp_demo_user);
DELETE FROM t_review
WHERE from_user_id IN (SELECT id FROM tmp_demo_user)
   OR to_user_id IN (SELECT id FROM tmp_demo_user)
   OR order_id IN (SELECT id FROM tmp_demo_order);

-- 4. 支付单、订单、帖子
DELETE FROM t_payment_order WHERE user_id IN (SELECT id FROM tmp_demo_user);
DELETE FROM trade_order
WHERE buyer_id IN (SELECT id FROM tmp_demo_user)
   OR seller_id IN (SELECT id FROM tmp_demo_user);
DELETE FROM trade_post WHERE publisher_id IN (SELECT id FROM tmp_demo_user);

-- 5. 陪审表现、钱包、账号
DELETE FROM t_juror_stat WHERE user_id IN (SELECT id FROM tmp_demo_user);
DELETE FROM wallet WHERE user_id IN (SELECT id FROM tmp_demo_user);
DELETE FROM t_user WHERE id IN (SELECT id FROM tmp_demo_user);

DROP TEMPORARY TABLE tmp_demo_case;
DROP TEMPORARY TABLE tmp_demo_order;
DROP TEMPORARY TABLE tmp_demo_user;

COMMIT;

-- 清理结果：三列都应为 0
SELECT (SELECT COUNT(*) FROM t_user WHERE username LIKE 'demo\_%')  AS demo_users_left,
       (SELECT COUNT(*) FROM trade_post WHERE publisher_id IN
            (SELECT id FROM t_user WHERE username LIKE 'demo\_%'))   AS demo_posts_left,
       (SELECT COUNT(*) FROM trade_order o
         WHERE NOT EXISTS (SELECT 1 FROM t_user u WHERE u.id = o.buyer_id)) AS orphan_orders_left;
