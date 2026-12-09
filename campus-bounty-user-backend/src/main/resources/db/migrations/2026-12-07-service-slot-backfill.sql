-- ============================================================================
-- 档期修复：给「没有未来可约时段」的在售服务补三个下午时段
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty (MySQL 8.0+)
-- 前置   : 已执行 2026-12-07-service-billing-cover.sql
-- 用途   : 存量与旧演示数据里的档期早已过期，页面上全是「暂无可约时段」。
--          本脚本只给「一条未来档期都没有」的在售服务补 +1/+4/+7 天的 14:00-16:00，
--          已有未来档期的服务一行都不动。
-- 适用   : 演示库、测试库，或经确认的存量库。**不要做成启动逻辑或定时任务**——
--          自动补档期等于平台替服务者承诺了他没空的时间。
-- 幂等   : 同帖同开始时间的唯一约束 + NOT EXISTS 重叠检查，重复执行不会重复插入。
-- 回滚   : 2026-12-07-service-slot-backfill-rollback.sql
-- 日期   : 2026-12-07
-- ============================================================================

SET NAMES utf8mb4;
USE campus_bounty;
-- 档期时间按北京时间理解：脚本与页面显示必须用同一个时区，否则会差 8 小时
SET time_zone = '+08:00';

SELECT DATABASE() AS current_schema, NOW() AS script_time;

-- 本次插入的标记时间：回滚靠它精确删除，不误伤服务者自己排的档期
SET @repair_tag = '2026-12-07 00:00:00';

-- 1. 先物化候选帖。
--    不能直接在 INSERT ... SELECT 里判断「没有未来档期」：插入第一批之后，
--    这个条件对同一帖就不再成立，剩下的时段会被自己的写入挡住。
DROP TEMPORARY TABLE IF EXISTS tmp_slot_backfill_posts;
CREATE TEMPORARY TABLE tmp_slot_backfill_posts (
    post_id BIGINT NOT NULL PRIMARY KEY,
    provider_id BIGINT NOT NULL
);

INSERT INTO tmp_slot_backfill_posts (post_id, provider_id)
SELECT p.id, p.publisher_id
FROM trade_post p
JOIN t_service_provider sp
  ON sp.user_id = p.publisher_id
 AND sp.status = 'APPROVED'
WHERE p.type = 'SERVICE'
  AND p.status = 'OPEN'
  -- 只给按档期成交的服务补：直购与按件计价都不按时间卖，
  -- 补出来的时段没有任何买家入口会用到，只是给服务者添乱
  AND COALESCE(p.billing_mode, 'FIXED_SLOT') IN ('FIXED_SLOT', 'HOURLY_SLOT')
  AND NOT EXISTS (
      SELECT 1 FROM t_service_slot s
      WHERE s.post_id = p.id
        AND s.status = 'OPEN'
        AND s.start_at > NOW()
  );

-- 2. 每个候选帖补三个两小时档期
INSERT IGNORE INTO t_service_slot
    (post_id, provider_id, start_at, end_at, status, order_id, created_at, updated_at)
SELECT c.post_id,
       c.provider_id,
       d.start_at,
       DATE_ADD(d.start_at, INTERVAL 2 HOUR),
       'OPEN',
       NULL,
       @repair_tag,
       @repair_tag
FROM tmp_slot_backfill_posts c
CROSS JOIN (
    SELECT TIMESTAMP(DATE_ADD(CURDATE(), INTERVAL 1 DAY), '14:00:00') AS start_at
    UNION ALL
    SELECT TIMESTAMP(DATE_ADD(CURDATE(), INTERVAL 4 DAY), '14:00:00')
    UNION ALL
    SELECT TIMESTAMP(DATE_ADD(CURDATE(), INTERVAL 7 DAY), '14:00:00')
) d
WHERE NOT EXISTS (
    SELECT 1
    FROM t_service_slot o
    WHERE o.post_id = c.post_id
      AND o.status <> 'CLOSED'
      AND o.start_at < DATE_ADD(d.start_at, INTERVAL 2 HOUR)
      AND o.end_at > d.start_at
);

-- 3. 自检：本次实际插入的行数（第二次执行应为 0）
SELECT 'slot_backfill_rows' AS check_item,
       COUNT(*) AS inserted
FROM t_service_slot
WHERE created_at = @repair_tag;

SELECT 'posts_still_without_future_slot' AS check_item,
       COUNT(*) AS remaining
FROM tmp_slot_backfill_posts c
WHERE NOT EXISTS (
    SELECT 1 FROM t_service_slot s
    WHERE s.post_id = c.post_id AND s.status = 'OPEN' AND s.start_at > NOW()
);

DROP TEMPORARY TABLE IF EXISTS tmp_slot_backfill_posts;