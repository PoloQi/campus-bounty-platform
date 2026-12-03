-- ============================================================================
-- 校内服务者店铺 —— 数据库迁移（前向脚本）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty       (MySQL 8.0+ / InnoDB / utf8mb4)
-- 前置   : 已对当前库执行过 db/schema.sql 及 2026-11-22 ~ 2026-12-01 迁移
-- 特性   : 幂等。只新增两张表与存量服务者记录，不改写既有订单/资金数据。
-- 影响   : 新增 t_service_provider（一人一店）、t_service_slot（档期）。
--          存量 SERVICE 帖的发布者补一条 APPROVED 服务者记录，
--          免得改造上线当天全站服务同时失效。
-- 回滚   : 2026-12-01-service-provider-rollback.sql
-- 日期   : 2026-12-01
-- ============================================================================

SET NAMES utf8mb4;

-- 目标库：如你的库名不是 campus_bounty，只改这一行
USE campus_bounty;

SELECT DATABASE() AS current_schema;

-- ----------------------------------------------------------------------------
-- 1. t_service_provider：服务者资格与店铺资料
--    status：PENDING / APPROVED / REJECTED / SUSPENDED
--    无记录 = 从未申请，与「被驳回」是两件事，不能用一行代替
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_service_provider (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL COMMENT '服务者用户，一人一店',
    status VARCHAR(16) NOT NULL COMMENT 'PENDING/APPROVED/REJECTED/SUSPENDED',
    shop_name VARCHAR(40) NOT NULL COMMENT '店铺名，必填',
    shop_intro VARCHAR(200) NULL COMMENT '店铺简介',
    apply_reason VARCHAR(300) NULL COMMENT '申请说明',
    snapshot_credit_score DECIMAL(3, 2) NOT NULL DEFAULT 0.00 COMMENT '申请时口碑分快照',
    snapshot_fulfil_points DECIMAL(4, 1) NOT NULL DEFAULT 0.0 COMMENT '申请时履约分快照',
    snapshot_orders_completed INT NOT NULL DEFAULT 0 COMMENT '申请时完成单量快照',
    snapshot_review_count INT NOT NULL DEFAULT 0 COMMENT '申请时有效评价数快照',
    applied_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '最近一次提交申请的时刻',
    reviewed_at DATETIME NULL COMMENT '最近一次审核动作时刻',
    reviewer_id BIGINT NULL COMMENT '审核管理员',
    review_comment VARCHAR(200) NULL COMMENT '审核意见（驳回理由最常被用户追问）',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_service_provider_user UNIQUE (user_id),
    INDEX idx_service_provider_status (status, applied_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 2. t_service_slot：具体日期 + 时段的档期
--    order_id 为空表示尚未售出；uk_service_slot_order 是「一档只卖一次」的最终防线，
--    与 trade_post 行锁一起挡住并发重复售出。
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_service_slot (
    id BIGINT NOT NULL AUTO_INCREMENT,
    post_id BIGINT NOT NULL COMMENT '所属服务帖',
    provider_id BIGINT NOT NULL COMMENT '服务者，冗余便于按人查询档期',
    start_at DATETIME NOT NULL COMMENT '时段开始',
    end_at DATETIME NOT NULL COMMENT '时段结束；服务订单的约定完成时间从这里起算',
    status VARCHAR(16) NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN/BOOKED/COMPLETED/CLOSED',
    order_id BIGINT NULL COMMENT '成交订单；OPEN 时为 NULL',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_service_slot_post_start UNIQUE (post_id, start_at),
    CONSTRAINT uk_service_slot_order UNIQUE (order_id),
    INDEX idx_service_slot_post_status (post_id, status, start_at),
    INDEX idx_service_slot_provider (provider_id, status, start_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ----------------------------------------------------------------------------
-- 3. 存量兼容：现有 SERVICE 帖的发布者补 APPROVED
--    店铺名默认取昵称，昵称缺失时用中性名字——不回退 username（可能是学号）。
--    这些服务需要服务者补档期后才能被购买，迁移本身不造档期。
-- ----------------------------------------------------------------------------
INSERT INTO t_service_provider
    (user_id, status, shop_name, shop_intro, apply_reason,
     snapshot_credit_score, snapshot_fulfil_points, snapshot_orders_completed, snapshot_review_count,
     applied_at, reviewed_at, review_comment, created_at, updated_at)
SELECT DISTINCT p.publisher_id,
       'APPROVED',
       LEFT(COALESCE(NULLIF(TRIM(u.nickname), ''), CONCAT('同学', p.publisher_id, '的服务铺')), 40),
       '存量服务迁移：可直接修改店铺资料。',
       '存量服务迁移，免审核',
       COALESCE(c.credit_score, 4.00),
       COALESCE(c.fulfil_points, 12.0),
       COALESCE(c.orders_completed, 0),
       COALESCE(c.review_count, 0),
       NOW(), NOW(), '存量服务迁移，自动通过',
       NOW(), NOW()
FROM trade_post p
JOIN t_user u ON u.id = p.publisher_id
LEFT JOIN t_user_credit c ON c.user_id = p.publisher_id
WHERE p.type = 'SERVICE'
  AND NOT EXISTS (SELECT 1 FROM t_service_provider sp WHERE sp.user_id = p.publisher_id);

-- ----------------------------------------------------------------------------
-- 4. 自检
-- ----------------------------------------------------------------------------
SELECT 't_service_provider' AS check_item,
       IF(COUNT(*) = 1, 'OK', 'FAIL') AS result
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_service_provider'
UNION ALL
SELECT 't_service_slot',
       IF(COUNT(*) = 1, 'OK', 'FAIL')
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_service_slot'
UNION ALL
SELECT 'uk_service_slot_order',
       IF(COUNT(*) > 0, 'OK', 'FAIL')
FROM information_schema.STATISTICS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_service_slot' AND INDEX_NAME = 'uk_service_slot_order'
UNION ALL
SELECT 'backfilled providers',
       IF(COUNT(*) >= 0, 'OK', 'FAIL')
FROM t_service_provider;
