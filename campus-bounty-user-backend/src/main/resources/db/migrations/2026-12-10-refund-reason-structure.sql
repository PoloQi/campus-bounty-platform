-- ============================================================================
-- 退款原因结构化 —— 数据库迁移（前向脚本，Phase 1）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty       (MySQL 8.0+ / InnoDB / utf8mb4)
-- 前置   : 已执行到 2026-11-30-s7-refund-claim.sql（t_refund_claim 已存在）
-- 特性   : 幂等。只加三列，不动任何既有列、不写任何业务数据。
-- 影响   : 三列全部可空。旧行保持 NULL，表示「旧口径」——前端展示时退回
--          reason_code + damage_level；不强制回填（共享库只有 2 个连接，
--          启动流程里跑全表回填会把连接占满）。
-- 说明   : damage_level 的非空约束保持不变：服务层始终先派生出具体档位再落库。
--          t_dispute_case.damage_level 本来就是 NULL 允许。
-- 回滚   : 2026-12-10-refund-reason-structure-rollback.sql
-- 日期   : 2026-12-10
-- ============================================================================

SET NAMES utf8mb4;

-- 目标库：如你的库名不是 campus_bounty，只改这一行
USE campus_bounty;

SELECT DATABASE() AS current_schema;

-- ----------------------------------------------------------------------------
-- 1. 协商单：场景化二级原因 / 客观影响范围 / 诉求
--    sub_reason_code 是「发生了什么」的事实描述，不是最终定责；
--    责任仍由小法庭/管理员通过 party_role 认定。
-- ----------------------------------------------------------------------------
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_refund_claim' AND COLUMN_NAME = 'sub_reason_code'
), 'DO 0', 'ALTER TABLE t_refund_claim ADD COLUMN sub_reason_code VARCHAR(32) NULL COMMENT ''场景化二级原因（原因树叶子）；NULL 表示旧口径'' AFTER reason_code');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_refund_claim' AND COLUMN_NAME = 'impact_scope'
), 'DO 0', 'ALTER TABLE t_refund_claim ADD COLUMN impact_scope VARCHAR(24) NULL COMMENT ''客观影响范围；NULL 表示旧口径'' AFTER sub_reason_code');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_refund_claim' AND COLUMN_NAME = 'remedy_type'
), 'DO 0', 'ALTER TABLE t_refund_claim ADD COLUMN remedy_type VARCHAR(24) NULL COMMENT ''诉求：全额/部分退款；NULL 表示旧口径'' AFTER impact_scope');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 2. 争议案件：升级时从协商单继承，买家/卖家直接立案时为请求里给的值
-- ----------------------------------------------------------------------------
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND COLUMN_NAME = 'sub_reason_code'
), 'DO 0', 'ALTER TABLE t_dispute_case ADD COLUMN sub_reason_code VARCHAR(32) NULL COMMENT ''场景化二级原因，从协商单继承'' AFTER reason_code');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND COLUMN_NAME = 'impact_scope'
), 'DO 0', 'ALTER TABLE t_dispute_case ADD COLUMN impact_scope VARCHAR(24) NULL COMMENT ''客观影响范围'' AFTER sub_reason_code');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND COLUMN_NAME = 'remedy_type'
), 'DO 0', 'ALTER TABLE t_dispute_case ADD COLUMN remedy_type VARCHAR(24) NULL COMMENT ''诉请的解决方式'' AFTER impact_scope');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 3. 自检
-- ----------------------------------------------------------------------------
SELECT 't_refund_claim.sub_reason_code' AS check_item,
       IF(COUNT(*) = 1, 'OK', 'FAIL') AS result
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_refund_claim' AND COLUMN_NAME = 'sub_reason_code'
UNION ALL
SELECT 't_refund_claim.impact_scope',
       IF(COUNT(*) = 1, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_refund_claim' AND COLUMN_NAME = 'impact_scope'
UNION ALL
SELECT 't_refund_claim.remedy_type',
       IF(COUNT(*) = 1, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_refund_claim' AND COLUMN_NAME = 'remedy_type'
UNION ALL
SELECT 't_dispute_case.sub_reason_code',
       IF(COUNT(*) = 1, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND COLUMN_NAME = 'sub_reason_code'
UNION ALL
SELECT 't_dispute_case.impact_scope',
       IF(COUNT(*) = 1, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND COLUMN_NAME = 'impact_scope'
UNION ALL
SELECT 't_dispute_case.remedy_type',
       IF(COUNT(*) = 1, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND COLUMN_NAME = 'remedy_type'
UNION ALL
SELECT 't_refund_claim.damage_level still not null',
       IF(IS_NULLABLE = 'NO', 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_refund_claim' AND COLUMN_NAME = 'damage_level';
