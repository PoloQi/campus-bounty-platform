-- ============================================================================
-- 判责规则表「原因 × 子原因 × 影响范围 × 责任方」 —— 回滚（Phase 2）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty       (MySQL 8.0+ / InnoDB / utf8mb4)
-- 影响   : 恢复旧唯一键 uk_rule_key(reason, damage, party)，删除新键与新索引，
--          再删两列。**回滚前必须先确认没有重复三元组**，否则旧键加不回去：
--          Phase 1 之后同一 reason × damage × party 可能对应多条子原因规则
--          （如 LATE 的 MINOR/MODERATE/MAJOR 三条恰好 damage 不同，暂无冲突；
--          但如果管理员在 Phase 2 期间新增过同三元组的规则，回滚会失败）。
--          脚本末尾会列出冲突行，供手工处理。
-- 日期   : 2026-12-10
-- ============================================================================

SET NAMES utf8mb4;

USE campus_bounty;

SELECT DATABASE() AS current_schema;

-- 冲突预检：有行就说明回滚会卡住，先人工合并/停用重复规则
SELECT reason_code, damage_level, party_role, COUNT(*) AS will_conflict
FROM t_rule_catalog
GROUP BY reason_code, damage_level, party_role
HAVING COUNT(*) > 1;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_rule_catalog' AND INDEX_NAME = 'uk_rule_scope_key'
), 'ALTER TABLE t_rule_catalog DROP INDEX uk_rule_scope_key', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @conflict = (
    SELECT COUNT(*) FROM (
        SELECT 1 FROM t_rule_catalog
        GROUP BY reason_code, damage_level, party_role
        HAVING COUNT(*) > 1
    ) d
);

SET @sql = IF(@conflict = 0 AND NOT EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_rule_catalog' AND INDEX_NAME = 'uk_rule_key'
), 'ALTER TABLE t_rule_catalog ADD CONSTRAINT uk_rule_key UNIQUE (reason_code, damage_level, party_role)', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_rule_catalog' AND INDEX_NAME = 'idx_rule_scope_lookup'
), 'DROP INDEX idx_rule_scope_lookup ON t_rule_catalog', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_rule_catalog' AND COLUMN_NAME = 'impact_scope'
), 'ALTER TABLE t_rule_catalog DROP COLUMN impact_scope', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_rule_catalog' AND COLUMN_NAME = 'sub_reason_code'
), 'ALTER TABLE t_rule_catalog DROP COLUMN sub_reason_code', 'DO 0');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SELECT 'uk_rule_key restored' AS check_item,
       IF(COUNT(*) = 3, 'OK', 'FAIL') AS result
FROM information_schema.STATISTICS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_rule_catalog' AND INDEX_NAME = 'uk_rule_key'
UNION ALL
SELECT 'rules still 17',
       IF(COUNT(*) = 17, 'OK', 'FAIL')
FROM t_rule_catalog;
