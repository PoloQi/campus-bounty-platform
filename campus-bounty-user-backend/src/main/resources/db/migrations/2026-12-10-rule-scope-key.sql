-- ============================================================================
-- 判责规则表改为「原因 × 子原因 × 影响范围 × 责任方」 —— 前向迁移（Phase 2）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty       (MySQL 8.0+ / InnoDB / utf8mb4)
-- 前置   : 已执行 2026-11-22-s5-liability.sql（t_rule_catalog 已存在，17 条规则）
--          以及 2026-12-10-refund-reason-structure.sql（案件/协商单已有三列）
-- 特性   : 幂等。加两列 → 按 rule_code 回填 → 检查重复 → 换唯一键 → 加索引。
-- 影响   : damage_level 保留原值且继续 NOT NULL，但不再参与唯一键；
--          它退居为「平台认定严重度」，只用于信用扣分档位与兼容回退。
-- 禁止   : 不要修改 2026-11-22-s5-liability.sql。项目没有 Flyway/Liquibase，
--          历史脚本必须保持不可变，改口径一律新开脚本。
-- 回滚   : 2026-12-10-rule-scope-key-rollback.sql
-- 日期   : 2026-12-10
-- ============================================================================

SET NAMES utf8mb4;

-- 目标库：如你的库名不是 campus_bounty，只改这一行
USE campus_bounty;

SELECT DATABASE() AS current_schema;

-- ----------------------------------------------------------------------------
-- 1. 加两列。NOT NULL DEFAULT 'ANY' 让既有行立刻合法，不需要先改数据再改约束。
--    sub_reason_code 刻意用 VARCHAR 而不是枚举：表里有 FORCE_MAJEURE / NO_EVIDENCE
--    这类保留伪 reason，以及大量 ANY 通配值，映射成枚举会在读行时抛转换异常。
-- ----------------------------------------------------------------------------
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_rule_catalog' AND COLUMN_NAME = 'sub_reason_code'
), 'DO 0', 'ALTER TABLE t_rule_catalog ADD COLUMN sub_reason_code VARCHAR(32) NOT NULL DEFAULT ''ANY'' COMMENT ''场景化二级原因；ANY 表示该规则不区分具体情形'' AFTER reason_code');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_rule_catalog' AND COLUMN_NAME = 'impact_scope'
), 'DO 0', 'ALTER TABLE t_rule_catalog ADD COLUMN impact_scope VARCHAR(24) NOT NULL DEFAULT ''ANY'' COMMENT ''客观影响范围；ANY 表示该规则不区分影响范围'' AFTER sub_reason_code');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 2. 按 rule_code 回填 17 条既有规则的新维度。
--    原则见计划「规则映射表」：
--      - 一个 reason 只有一条规则的（NOT_DELIVERED / DAMAGE / OFF_PLATFORM / ABUSE
--        / 两条兜底），必须留 ANY/ANY 作为 reason 级回退，否则另一个叶子查不到规则；
--      - LATE / MISMATCH / QUALITY 的同原因多档按客观阈值拆成三个子原因；
--      - damage_level 一律保留原值，不动。
--    按 rule_code 定位而不是按三元组，重复执行只会写同样的值，天然幂等。
-- ----------------------------------------------------------------------------
UPDATE t_rule_catalog SET sub_reason_code = 'LATE_LE_1H',     impact_scope = 'PARTIAL_TIME' WHERE rule_code = 'LATE_MINOR';
UPDATE t_rule_catalog SET sub_reason_code = 'LATE_1_TO_6H',   impact_scope = 'PARTIAL_TIME' WHERE rule_code = 'LATE_MODERATE';
UPDATE t_rule_catalog SET sub_reason_code = 'LATE_GT_6H',     impact_scope = 'PARTIAL_TIME' WHERE rule_code = 'LATE_MAJOR';
UPDATE t_rule_catalog SET sub_reason_code = 'MINOR_DIFF',     impact_scope = 'PARTIAL_ITEM' WHERE rule_code = 'MISMATCH_MINOR';
UPDATE t_rule_catalog SET sub_reason_code = 'CORE_DIFF',      impact_scope = 'PARTIAL_ITEM' WHERE rule_code = 'MISMATCH_MAJOR';
UPDATE t_rule_catalog SET sub_reason_code = 'NOT_AS_AGREED',  impact_scope = 'WHOLE_ORDER'  WHERE rule_code = 'MISMATCH_SEVERE';
UPDATE t_rule_catalog SET sub_reason_code = 'MINOR_DEFECT',   impact_scope = 'PARTIAL_ITEM' WHERE rule_code = 'QUALITY_MINOR';
UPDATE t_rule_catalog SET sub_reason_code = 'NEEDS_REWORK',   impact_scope = 'PARTIAL_ITEM' WHERE rule_code = 'QUALITY_MAJOR';
UPDATE t_rule_catalog SET sub_reason_code = 'UNUSABLE',       impact_scope = 'WHOLE_ORDER'  WHERE rule_code = 'QUALITY_TOTAL';
UPDATE t_rule_catalog SET sub_reason_code = 'SELLER_NO_SHOW', impact_scope = 'WHOLE_ORDER'  WHERE rule_code = 'NO_SHOW_SELLER';
UPDATE t_rule_catalog SET sub_reason_code = 'BUYER_NO_SHOW',  impact_scope = 'WHOLE_ORDER'  WHERE rule_code = 'NO_SHOW_BUYER';

-- 只有一条规则的 reason：显式写 ANY/ANY，避免被上面漏掉后仍是默认值的误会
UPDATE t_rule_catalog SET sub_reason_code = 'ANY', impact_scope = 'ANY'
WHERE rule_code IN ('NOT_DELIVERED_TOTAL', 'DAMAGE_MAJOR', 'OFF_PLATFORM',
                    'ABUSE_APPEAL', 'FORCE_MAJEURE', 'NO_EVIDENCE_BOTH');

-- 回填后自检：17 条里应当有任何一条还停在「未回填」状态（新列默认就是 ANY，
-- 所以只能按 rule_code 数「有没有落回表里」）
SELECT 'rules_total' AS check_item, IF(COUNT(*) = 17, 'OK', 'FAIL') AS result
FROM t_rule_catalog;

-- 有具体子原因的 11 条：LATE ×3、MISMATCH ×3、QUALITY ×3、NO_SHOW ×2；
-- 其余 6 条保持 ANY/ANY 作为 reason 级回退
SELECT 'rules_scoped' AS check_item,
       IF(SUM(sub_reason_code <> 'ANY' AND impact_scope <> 'ANY') = 11, 'OK', 'FAIL') AS result
FROM t_rule_catalog;

-- ----------------------------------------------------------------------------
-- 3. 重复检查。新唯一键 (reason, sub, impact, party) 必须无重复才能加上；
--    有重复先查清楚是哪两条，不要靠改一键二键硬凑。
-- ----------------------------------------------------------------------------
SELECT reason_code, sub_reason_code, impact_scope, party_role, COUNT(*) AS duplicated
FROM t_rule_catalog
GROUP BY reason_code, sub_reason_code, impact_scope, party_role
HAVING COUNT(*) > 1;

-- ----------------------------------------------------------------------------
-- 4. 换唯一键。旧键 uk_rule_key(reason, damage, party) 会把「同一子原因的三个档位」
--    误判成冲突，必须去掉；damage_level 保留在表里，只退出唯一性约束。
-- ----------------------------------------------------------------------------
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_rule_catalog' AND INDEX_NAME = 'uk_rule_key'
), 'ALTER TABLE t_rule_catalog DROP INDEX uk_rule_key', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @dup = (
    SELECT COUNT(*) FROM (
        SELECT 1 FROM t_rule_catalog
        GROUP BY reason_code, sub_reason_code, impact_scope, party_role
        HAVING COUNT(*) > 1
    ) d
);

SET @sql = IF(@dup = 0 AND NOT EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_rule_catalog' AND INDEX_NAME = 'uk_rule_scope_key'
), 'ALTER TABLE t_rule_catalog ADD CONSTRAINT uk_rule_scope_key UNIQUE (reason_code, sub_reason_code, impact_scope, party_role)', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- 新维度的查表索引。旧 idx_rule_lookup(reason, damage, enabled) 保留给兼容回退。
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_rule_catalog' AND INDEX_NAME = 'idx_rule_scope_lookup'
), 'DO 0', 'CREATE INDEX idx_rule_scope_lookup ON t_rule_catalog (reason_code, sub_reason_code, impact_scope, enabled)');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 5. 自检
-- ----------------------------------------------------------------------------
SELECT 't_rule_catalog.sub_reason_code' AS check_item,
       IF(COUNT(*) = 1 AND MAX(IS_NULLABLE) = 'NO', 'OK', 'FAIL') AS result
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_rule_catalog' AND COLUMN_NAME = 'sub_reason_code'
UNION ALL
SELECT 't_rule_catalog.impact_scope',
       IF(COUNT(*) = 1 AND MAX(IS_NULLABLE) = 'NO', 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_rule_catalog' AND COLUMN_NAME = 'impact_scope'
UNION ALL
SELECT 'uk_rule_scope_key',
       IF(COUNT(*) = 4, 'OK', 'FAIL')
FROM information_schema.STATISTICS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_rule_catalog' AND INDEX_NAME = 'uk_rule_scope_key'
UNION ALL
SELECT 'uk_rule_key dropped',
       IF(COUNT(*) = 0, 'OK', 'FAIL')
FROM information_schema.STATISTICS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_rule_catalog' AND INDEX_NAME = 'uk_rule_key'
UNION ALL
SELECT 'idx_rule_scope_lookup',
       IF(COUNT(*) > 0, 'OK', 'FAIL')
FROM information_schema.STATISTICS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_rule_catalog' AND INDEX_NAME = 'idx_rule_scope_lookup'
UNION ALL
SELECT 'idx_rule_lookup kept (legacy fallback)',
       IF(COUNT(*) > 0, 'OK', 'FAIL')
FROM information_schema.STATISTICS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_rule_catalog' AND INDEX_NAME = 'idx_rule_lookup'
UNION ALL
SELECT 'damage_level still NOT NULL',
       IF(COUNT(*) = 1 AND MAX(IS_NULLABLE) = 'NO', 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_rule_catalog' AND COLUMN_NAME = 'damage_level';
