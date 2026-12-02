-- ============================================================================
-- 退款 / 售后协商单 —— 数据库迁移（前向脚本）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty       (MySQL 8.0+ / InnoDB / utf8mb4)
-- 前置   : 已对当前库执行过 db/schema.sql 及 2026-11-22 ~ 2026-11-29 迁移
-- 特性   : 幂等。新建协商单表、给争议案件加协商单外键列、补两个索引。
-- 影响   : 不改写任何既有订单；历史案件 refund_claim_id 保持 NULL，
--          表示「当年是直接立案的」，正好保留旧流程的痕迹。
-- 回滚   : 2026-11-30-s7-refund-claim-rollback.sql
-- 日期   : 2026-11-30
-- ============================================================================

SET NAMES utf8mb4;

-- 目标库：如你的库名不是 campus_bounty，只改这一行
USE campus_bounty;

SELECT DATABASE() AS current_schema;

-- ----------------------------------------------------------------------------
-- 1. 协商单表。买家对交易不满意的第一站：
--    PENDING → AGREED / REJECTED / WITHDRAWN / EXPIRED，谈崩的再 ESCALATED 成案件。
--    订单侧对应状态 REFUNDING（协商中原订单离开正常运行态）。
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_refund_claim (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  order_id BIGINT NOT NULL COMMENT '所属订单',
  buyer_id BIGINT NOT NULL COMMENT '申请人，恒为买家',
  seller_id BIGINT NOT NULL COMMENT '被申请人，恒为接单者',
  scope VARCHAR(16) NOT NULL COMMENT 'ONGOING 进行中退款 / AFTER_SALE 完成后售后',
  reason_code VARCHAR(24) NOT NULL COMMENT '事由，沿用判责规则库的受控枚举',
  damage_level VARCHAR(16) NOT NULL COMMENT '损害程度，升级成案件时直接用',
  reason VARCHAR(500) NOT NULL COMMENT '事实说明',
  amount DECIMAL(10, 2) NOT NULL COMMENT '申请退款金额',
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/AGREED/REJECTED/WITHDRAWN/EXPIRED/ESCALATED',
  seller_reply VARCHAR(200) NULL COMMENT '接单者答复说明',
  replied_at DATETIME NULL COMMENT '答复时刻',
  respond_deadline DATETIME NOT NULL COMMENT '答复时限，超时视为协商不成',
  refunded_amount DECIMAL(30, 2) NOT NULL DEFAULT 0.00 COMMENT '实际退款额；余额不足时小于申请额',
  from_status VARCHAR(16) NULL COMMENT '协商前订单状态，拒绝/超时/撤回时原路退回',
  escalated_case_id BIGINT NULL COMMENT '升级后生成的案件 id',
  late_respond TINYINT NOT NULL DEFAULT 0 COMMENT '接单者超时未答复',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  closed_at DATETIME NULL,
  KEY idx_refund_claim_order (order_id, id),
  KEY idx_refund_claim_status (status, respond_deadline),
  KEY idx_refund_claim_buyer (buyer_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='退款/售后协商单：买家不满意的第一站';

-- ----------------------------------------------------------------------------
-- 2. 案件回指协商单：判责与时间线要能看到「先谈过什么」
-- ----------------------------------------------------------------------------
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND COLUMN_NAME = 'refund_claim_id'
), 'DO 0', 'ALTER TABLE t_dispute_case ADD COLUMN refund_claim_id BIGINT NULL COMMENT ''由哪张协商单升级而来；NULL 表示未协商直接立案'' AFTER legacy_appeal_id');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND INDEX_NAME = 'idx_case_refund_claim'
), 'DO 0', 'CREATE INDEX idx_case_refund_claim ON t_dispute_case (refund_claim_id)');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 3. 自检
-- ----------------------------------------------------------------------------
SELECT 't_refund_claim' AS check_item,
       IF(COUNT(*) = 1, 'OK', 'FAIL') AS result
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_refund_claim'
UNION ALL
SELECT 't_dispute_case.refund_claim_id',
       IF(COUNT(*) = 1, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND COLUMN_NAME = 'refund_claim_id'
UNION ALL
SELECT 'idx_case_refund_claim',
       IF(COUNT(*) > 0, 'OK', 'FAIL')
FROM information_schema.STATISTICS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND INDEX_NAME = 'idx_case_refund_claim';
