package com.campus.bounty.dispute;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static com.campus.bounty.support.MigrationSqlAssert.assertColumnsCovered;
import static com.campus.bounty.support.MigrationSqlAssert.declaredColumns;
import static com.campus.bounty.support.MigrationSqlAssert.read;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2 迁移契约：规则表加列、换唯一键。
 *
 * <p>为什么必须读脚本而不是只看实体：H2 的 create-drop 会照实体建表，
 * 实体写对了、脚本漏了，测试照样全绿，直到生产 {@code ddl-auto=validate}
 * 在启动阶段炸掉。换键同理——键只存在于 SQL 里，实体注解骗不了 MySQL。
 */
class MigrationContractRuleScopeTest {
    private static final Path MIGRATIONS = Path.of("src/main/resources/db/migrations");
    private static final Path FORWARD = MIGRATIONS.resolve("2026-12-10-rule-scope-key.sql");
    private static final Path ROLLBACK = MIGRATIONS.resolve("2026-12-10-rule-scope-key-rollback.sql");

    @Test
    void rule_catalog_gains_the_two_scope_columns() throws IOException {
        assertColumnsCovered(RuleCatalog.class, List.of("sub_reason_code", "impact_scope"), read(FORWARD));
        assertTrue(declaredColumns(RuleCatalog.class).containsAll(
                        List.of("reason_code", "sub_reason_code", "impact_scope", "party_role", "damage_level")),
                "四元组键要用到的列必须都在实体里声明");
    }

    @Test
    void forward_script_swaps_the_unique_key() throws IOException {
        String sql = read(FORWARD);
        assertTrue(sql.contains("DROP INDEX uk_rule_key"), "旧三元组唯一键必须去掉，否则同档多叶子会撞键");
        assertTrue(sql.contains("uk_rule_scope_key UNIQUE (reason_code, sub_reason_code, impact_scope, party_role)"),
                "新四元组唯一键缺失");
        assertTrue(sql.contains("idx_rule_scope_lookup"), "新维度的查表索引缺失");
        assertTrue(sql.contains("idx_rule_lookup"), "旧索引要保留给兼容回退");
    }

    @Test
    void columns_are_not_null_with_any_default() throws IOException {
        String sql = read(FORWARD);
        // NOT NULL DEFAULT 'ANY'：既有 17 行立刻合法，不需要「先改数据再改约束」
        assertTrue(sql.contains("sub_reason_code VARCHAR(32) NOT NULL DEFAULT ''ANY''"));
        assertTrue(sql.contains("impact_scope VARCHAR(24) NOT NULL DEFAULT ''ANY''"));
    }

    @Test
    void forward_script_is_idempotent_and_guards_the_key() throws IOException {
        String sql = read(FORWARD);
        assertTrue(count(sql, "PREPARE s FROM @sql") >= 5, "加列、换键、建索引都要存在性判断");
        assertTrue(sql.contains("@dup"), "加唯一键之前必须先算重复数，有重复不能硬加");
        assertTrue(sql.contains("AS check_item"), "迁移带自检 SELECT");
    }

    @Test
    void rollback_restores_the_old_key_and_drops_the_columns() throws IOException {
        String sql = read(ROLLBACK);
        assertTrue(sql.contains("ADD CONSTRAINT uk_rule_key UNIQUE (reason_code, damage_level, party_role)"),
                "回滚必须把旧三元组键加回去");
        assertTrue(sql.contains("DROP INDEX uk_rule_scope_key"));
        assertTrue(sql.contains("DROP COLUMN sub_reason_code"));
        assertTrue(sql.contains("DROP COLUMN impact_scope"));
        assertTrue(sql.contains("will_conflict"), "回滚前必须先把「旧键加不回去」的冲突行列出来");
        // damage_level 从未被删，回滚后仍能按旧口径判责
        assertFalse(sql.contains("DROP COLUMN damage_level"));
    }

    @Test
    void historical_s5_script_is_untouched() throws IOException {
        // 历史脚本不可变：Phase 2 的口径变更只能出现在新脚本里
        String base = read(MIGRATIONS.resolve("2026-11-22-s5-liability.sql"));
        assertEquals(0, count(base, "sub_reason_code"), "不得回改 S5 的建表语句");
        assertEquals(0, count(base, "impact_scope"));
    }

    private int count(String text, String needle) {
        int found = 0;
        int index = text.indexOf(needle);
        while (index >= 0) {
            found++;
            index = text.indexOf(needle, index + needle.length());
        }
        return found;
    }
}
