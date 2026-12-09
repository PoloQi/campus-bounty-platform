-- ============================================================================
-- 档期修复（回滚）
-- ----------------------------------------------------------------------------
-- 只删除本脚本补出来的档期：以 created_at 标记定位，且必须仍是未售出的 OPEN 行。
-- 已被买走的档期（status=BOOKED 或 order_id 非空）一律不动——那些线上已经有订单。
-- ============================================================================

SET NAMES utf8mb4;
USE campus_bounty;
SET time_zone = '+08:00';

SET @repair_tag = '2026-12-07 00:00:00';

-- 先看一眼有没有被买走再动手
SELECT 'booked_repair_slots' AS check_item, COUNT(*) AS booked
FROM t_service_slot
WHERE created_at = @repair_tag
  AND (status <> 'OPEN' OR order_id IS NOT NULL);

DELETE FROM t_service_slot
WHERE created_at = @repair_tag
  AND status = 'OPEN'
  AND order_id IS NULL;