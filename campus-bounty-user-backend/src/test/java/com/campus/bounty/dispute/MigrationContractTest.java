package com.campus.bounty.dispute;

import com.campus.bounty.trade.TradeOrder;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static com.campus.bounty.support.MigrationSqlAssert.assertColumnsCovered;
import static com.campus.bounty.support.MigrationSqlAssert.assertColumnsMatch;
import static com.campus.bounty.support.MigrationSqlAssert.read;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 迁移契约：实体声明的列必须真的被迁移脚本建出来。
 *
 * <p>H2 的 create-drop 会照着实体建表，所以"实体写错了列名"在测试里永远发现不了，
 * 一到生产 {@code ddl-auto=validate} 才炸在启动阶段。这里直接把脚本当合同读一遍。
 *
 * <p>断言工具本身在 {@code support.MigrationSqlAssert}，S6 的契约测试共用同一套推导规则。
 */
class MigrationContractTest {
    private static final Path MIGRATIONS = Path.of("src/main/resources/db/migrations");
    private static final Path BASE = MIGRATIONS.resolve("2026-11-22-s5-liability.sql");
    private static final Path FOLLOWUP = MIGRATIONS.resolve("2026-11-24-s5-followup.sql");

    /** 与 RuleCatalogBootstrap / 迁移脚本第 3 节必须完全一致的 17 条 */
    private static final List<String> RULE_CODES = List.of(
            "NOT_DELIVERED_TOTAL", "LATE_MINOR", "LATE_MODERATE", "LATE_MAJOR",
            "MISMATCH_MINOR", "MISMATCH_MAJOR", "MISMATCH_SEVERE",
            "QUALITY_MINOR", "QUALITY_MAJOR", "QUALITY_TOTAL",
            "DAMAGE_MAJOR", "NO_SHOW_SELLER", "NO_SHOW_BUYER",
            "OFF_PLATFORM", "ABUSE_APPEAL", "FORCE_MAJEURE", "NO_EVIDENCE_BOTH");

    @Test
    void base_script_declares_all_seventeen_rules() throws IOException {
        String sql = read(BASE);

        for (String code : RULE_CODES) {
            assertTrue(sql.contains(code), "迁移脚本缺少规则 " + code);
        }
        // 规则条数断言放在数据库里做（脚本末尾的自检会数），这里只保证代码清单没漏
        assertEquals(17, RULE_CODES.size());
    }

    @Test
    void followup_script_adds_penalty_order_refund_and_appeal_index() throws IOException {
        String sql = read(FOLLOWUP);

        assertTrue(sql.contains("t_penalty") && sql.contains("order_id"),
                "追偿要能按订单确定收款方，t_penalty.order_id 不能少");
        assertTrue(sql.contains("refunded_amount"), "售后退款累计列缺失");
        assertTrue(sql.contains("idx_appeal_case_applicant"), "每方一次的限制要靠这个索引");
    }

    @Test
    void penalty_entity_matches_migration() throws IOException {
        assertColumnsMatch(Penalty.class, read(BASE) + read(FOLLOWUP));
    }

    @Test
    void verdict_appeal_entity_matches_migration() throws IOException {
        assertColumnsMatch(VerdictAppeal.class, read(BASE));
    }

    @Test
    void new_trade_order_columns_match_migration() throws IOException {
        assertColumnsCovered(TradeOrder.class, List.of(
                        "cancel_by", "cancel_reason", "cancel_penalty", "cancelled_at", "refunded_amount"),
                read(BASE) + read(FOLLOWUP));
    }

    @Test
    void new_case_and_verdict_columns_match_migration() throws IOException {
        String sql = read(BASE);
        assertColumnsCovered(DisputeCase.class, List.of("liability", "damage_level", "rule_code",
                "rule_version", "liability_note", "appeal_deadline", "late_respond"), sql);
        assertColumnsCovered(Verdict.class, List.of("liability", "damage_level", "ratio",
                "rule_code", "rule_version"), sql);
        assertColumnsCovered(CaseEvidence.class, List.of("round_no"), sql);
    }
}
