package com.campus.bounty.dispute;

import com.campus.bounty.support.MigrationSqlAssert;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 小法庭递补迁移契约。
 *
 * <p>H2 的 create-drop 照实体建表，列名写错永远不会在测试里暴露；
 * 这里直接读脚本对照实体与关键索引，避免上线时 {@code ddl-auto=validate} 才炸。
 */
class MigrationContractJuryLadderTest {
    private static final Path MIGRATIONS = Path.of("src/main/resources/db/migrations");
    private static final Path FORWARD = MIGRATIONS.resolve("2026-11-29-s7-jury-ladder.sql");
    private static final Path ROLLBACK = MIGRATIONS.resolve("2026-11-29-s7-jury-ladder-rollback.sql");

    @Test
    void case_entity_columns_are_declared_in_the_script() throws IOException {
        String sql = MigrationSqlAssert.read(FORWARD);
        MigrationSqlAssert.assertColumnsCovered(DisputeCase.class,
                List.of("voting_started_at", "jury_round"), sql);
    }

    @Test
    void invite_table_matches_the_entity() throws IOException {
        String sql = MigrationSqlAssert.read(FORWARD);

        assertTrue(MigrationSqlAssert.createdTables(sql).contains("t_jury_invite"),
                "脚本必须建出 t_jury_invite");
        MigrationSqlAssert.assertColumnsMatch(JuryInvite.class, sql);
        assertTrue(sql.contains("uk_jury_invite_case_juror"), "一人一案只推一次靠唯一键兜底");
        assertTrue(sql.contains("idx_jury_invite_juror"), "在持邀请计数需要 (juror, status, expire) 索引");
        assertTrue(sql.contains("idx_jury_invite_case_round"), "按轮次查本案邀请需要索引");
    }

    @Test
    void script_is_idempotent_and_only_touches_expected_columns() throws IOException {
        String sql = MigrationSqlAssert.read(FORWARD);

        assertTrue(sql.contains("information_schema.COLUMNS"), "加列前必须判存在");
        assertTrue(sql.contains("PREPARE"), "幂等依赖 PREPARE/EXECUTE");
        assertTrue(sql.contains("CREATE TABLE IF NOT EXISTS t_jury_invite"), "建表必须可重跑");
        assertFalse(sql.contains("DROP TABLE"), "前向脚本不得删表");
        assertFalse(sql.contains("ALTER TABLE trade_post"), "本迁移不碰交易帖");
    }

    @Test
    void rollback_removes_only_what_this_migration_added() throws IOException {
        String rollback = MigrationSqlAssert.read(ROLLBACK);
        Set<String> tables = MigrationSqlAssert.createdTables(rollback);

        assertTrue(rollback.contains("DROP TABLE IF EXISTS t_jury_invite"));
        assertFalse(tables.contains("t_dispute_case"), "回滚不得删除案件主表");
        assertTrue(rollback.contains("DROP COLUMN jury_round"));
        assertTrue(rollback.contains("DROP COLUMN voting_started_at"));
    }
}
