-- ============================================================================
-- 定向邀请状态机 —— 数据库迁移（前向脚本）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty       (MySQL 8.0+ / InnoDB / utf8mb4)
-- 前置   : 已对当前库执行过 db/schema.sql 及 2026-11-22 ~ 2026-11-29 迁移
-- 特性   : 幂等。给 trade_post 加三列、新建屏蔽表、回填历史定向帖。
-- 影响   : 不改写任何非邀请帖；回填只针对 invite_status 为空的历史定向帖。
-- 回滚   : 2026-11-29-s7-invite-state-rollback.sql
-- 日期   : 2026-11-29
-- ============================================================================

SET NAMES utf8mb4;

-- 目标库：如你的库名不是 campus_bounty，只改这一行
USE campus_bounty;

SELECT DATABASE() AS current_schema;

-- ----------------------------------------------------------------------------
-- 1. trade_post：邀请状态、已读时刻、邀请有效期
--    资金与订单状态仍以 trade_order 为准；invite_status 只回答「这条邀请怎么了」。
-- ----------------------------------------------------------------------------
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_post' AND COLUMN_NAME = 'invite_status'
), 'DO 0', 'ALTER TABLE trade_post ADD COLUMN invite_status VARCHAR(16) NULL COMMENT ''PENDING/ACCEPTED/REJECTED/EXPIRED/WITHDRAWN；NULL 表示公开帖'' AFTER invited_seller_id');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_post' AND COLUMN_NAME = 'invite_read_at'
), 'DO 0', 'ALTER TABLE trade_post ADD COLUMN invite_read_at DATETIME NULL COMMENT ''被邀请人首次打开邀请的时刻'' AFTER invite_status');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_post' AND COLUMN_NAME = 'invite_expire_at'
), 'DO 0', 'ALTER TABLE trade_post ADD COLUMN invite_expire_at DATETIME NULL COMMENT ''邀请有效期，默认等于接单截止'' AFTER invite_read_at');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 2. 索引：过期扫描（invite_status, invite_expire_at）与当日配额（publisher_id, created_at）
-- ----------------------------------------------------------------------------
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_post' AND INDEX_NAME = 'idx_trade_post_invite_pending'
), 'DO 0', 'CREATE INDEX idx_trade_post_invite_pending ON trade_post (invite_status, invite_expire_at)');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_post' AND INDEX_NAME = 'idx_trade_post_publisher_created'
), 'DO 0', 'CREATE INDEX idx_trade_post_publisher_created ON trade_post (publisher_id, created_at)');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 3. 邀请屏蔽：被邀请人拒绝时可选「不再接收此人邀请」
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_invite_block (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  invitee_id BIGINT NOT NULL,
  publisher_id BIGINT NOT NULL,
  created_at DATETIME NOT NULL,
  UNIQUE KEY uk_invite_block (invitee_id, publisher_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='邀请屏蔽：被邀请人不再接收某发布者的邀请';

-- ----------------------------------------------------------------------------
-- 4. 回填历史定向帖。只处理 invite_status 为空的行，可重复执行。
-- ----------------------------------------------------------------------------
UPDATE trade_post p
LEFT JOIN trade_order o ON o.post_id = p.id
SET p.invite_status = CASE
      WHEN o.status IN ('IN_PROGRESS','CONFIRMING','DISPUTED','COMPLETED','AFTER_SALE','REFUNDED') THEN 'ACCEPTED'
      WHEN o.status = 'CANCELLED' THEN 'WITHDRAWN'
      WHEN p.deadline IS NOT NULL AND p.deadline <= NOW() THEN 'EXPIRED'
      ELSE 'PENDING'
    END,
    p.invite_expire_at = p.deadline
WHERE p.invited_seller_id IS NOT NULL
  AND p.invite_status IS NULL;

-- ----------------------------------------------------------------------------
-- 5. 自检
-- ----------------------------------------------------------------------------
SELECT 'trade_post.invite_status' AS check_item,
       IF(COUNT(*) = 1, 'OK', 'FAIL') AS result
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_post' AND COLUMN_NAME = 'invite_status'
UNION ALL
SELECT 'trade_post.invite_read_at',
       IF(COUNT(*) = 1, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_post' AND COLUMN_NAME = 'invite_read_at'
UNION ALL
SELECT 'trade_post.invite_expire_at',
       IF(COUNT(*) = 1, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_post' AND COLUMN_NAME = 'invite_expire_at'
UNION ALL
SELECT 't_invite_block',
       IF(COUNT(*) = 1, 'OK', 'FAIL')
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_invite_block'
UNION ALL
SELECT 'idx_trade_post_invite_pending',
       IF(COUNT(*) > 0, 'OK', 'FAIL')
FROM information_schema.STATISTICS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_post'
  AND INDEX_NAME = 'idx_trade_post_invite_pending'
UNION ALL
SELECT 'no_pending_invite_left_null',
       IF(COUNT(*) = 0, 'OK', 'FAIL')
FROM trade_post
WHERE invited_seller_id IS NOT NULL AND invite_status IS NULL;
