package com.campus.bounty.dispute;

import com.campus.bounty.trade.RefundClaim;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static com.campus.bounty.support.MigrationSqlAssert.assertColumnsCovered;
import static com.campus.bounty.support.MigrationSqlAssert.read;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 1 迁移契约：三列必须真的被脚本建出来，且列名与实体逐字一致。
 *
 * <p>刻意<b>不</b>用 {@code assertColumnsMatch}：新迁移只包含这三列，
 * 拿它去比对整个实体必然因为缺少旧列而失败。这里只校验「新增的列」，
 * 老列的契约仍由 {@code MigrationContractTest} 与 S7 的脚本负责。
 */
class MigrationContractRefundReasonTest {
    private static final Path MIGRATIONS = Path.of("src/main/resources/db/migrations");
    private static final Path FORWARD = MIGRATIONS.resolve("2026-12-10-refund-reason-structure.sql");
    private static final Path ROLLBACK = MIGRATIONS.resolve("2026-12-10-refund-reason-structure-rollback.sql");
    private static final List<String> NEW_COLUMNS = List.of("sub_reason_code", "impact_scope", "remedy_type");

    @Test
    void refund_claim_gains_the_three_fact_columns() throws IOException {
        assertColumnsCovered(RefundClaim.class, NEW_COLUMNS, read(FORWARD));
    }

    @Test
    void dispute_case_gains_the_three_fact_columns() throws IOException {
        assertColumnsCovered(DisputeCase.class, NEW_COLUMNS, read(FORWARD));
    }

    @Test
    void columns_are_nullable_so_old_clients_still_work() throws IOException {
        String sql = read(FORWARD);
        // 三列全部可空：旧客户端只传 damageLevel 时不会因为 NOT NULL 而写不进去
        assertTrue(sql.contains("sub_reason_code VARCHAR(32) NULL"));
        assertTrue(sql.contains("impact_scope VARCHAR(24) NULL"));
        assertTrue(sql.contains("remedy_type VARCHAR(24) NULL"));
        // damage_level 的可空性不变：服务层始终先派生具体档位再落库
        assertTrue(sql.contains("damage_level"), "damage_level 的自检不能少");
        assertFalse(sql.contains("ALTER TABLE t_refund_claim MODIFY"), "Phase 1 不放松 damage_level 的约束");
    }

    @Test
    void forward_script_is_idempotent_and_self_checks() throws IOException {
        String sql = read(FORWARD);
        // 幂等：每条 ALTER 前面都有 information_schema 判断，重复执行不会炸
        assertEquals(6, countOccurrences(sql, "IF(EXISTS ("), "六条 ALTER TABLE 各自要做存在性判断");
        assertEquals(6, countOccurrences(sql, "PREPARE s FROM @sql"), "六条 ALTER TABLE 都要 PREPARE");
        assertTrue(sql.contains("AS check_item"), "迁移带自检 SELECT");
        assertTrue(sql.contains("UNION ALL"));
    }

    @Test
    void rollback_drops_exactly_what_forward_added() throws IOException {
        String sql = read(ROLLBACK);
        for (String column : NEW_COLUMNS) {
            assertTrue(sql.contains("DROP COLUMN " + column), "回滚脚本缺少 " + column);
        }
        assertTrue(sql.contains("t_refund_claim") && sql.contains("t_dispute_case"));
        // 回滚后仍要能按旧口径判责
        assertTrue(sql.contains("damage_level"));
    }

    private int countOccurrences(String text, String needle) {
        int count = 0;
        int index = text.indexOf(needle);
        while (index >= 0) {
            count++;
            index = text.indexOf(needle, index + needle.length());
        }
        return count;
    }
}
