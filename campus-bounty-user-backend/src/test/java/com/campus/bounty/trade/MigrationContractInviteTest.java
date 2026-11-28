package com.campus.bounty.trade;

import com.campus.bounty.support.MigrationSqlAssert;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 定向邀请迁移契约：H2 create-drop 照实体建表，发现不了生产上少列的问题，
 * 这里直接读脚本对照。
 */
class MigrationContractInviteTest {
    private static final Path MIGRATIONS = Path.of("src/main/resources/db/migrations");
    private static final Path FORWARD = MIGRATIONS.resolve("2026-11-28-bounty-invite.sql");
    private static final Path ROLLBACK = MIGRATIONS.resolve("2026-11-28-bounty-invite-rollback.sql");

    @Test
    void forward_script_adds_invited_seller_column_and_index() throws IOException {
        String sql = MigrationSqlAssert.read(FORWARD);

        MigrationSqlAssert.assertColumnsCovered(TradePost.class, List.of("invited_seller_id"), sql);
        assertTrue(sql.contains("idx_trade_post_invited"), "缺少按被邀请人取邀请的索引");
    }

    @Test
    void forward_script_is_idempotent_and_does_not_backfill() throws IOException {
        String sql = MigrationSqlAssert.read(FORWARD);

        assertTrue(sql.contains("information_schema.COLUMNS"), "加列前必须判存在，脚本要能重跑");
        assertTrue(sql.contains("information_schema.STATISTICS"), "建索引前必须判存在");
        assertTrue(sql.contains("PREPARE"), "幂等依赖 PREPARE/EXECUTE");
        assertFalse(sql.contains("UPDATE trade_post"), "迁移只加列，不改写既有数据");
    }

    @Test
    void rollback_removes_only_the_column_and_index() throws IOException {
        String rollback = MigrationSqlAssert.read(ROLLBACK);

        assertTrue(rollback.contains("DROP INDEX idx_trade_post_invited"));
        assertTrue(rollback.contains("DROP COLUMN invited_seller_id"));
        assertFalse(rollback.contains("DROP TABLE trade_post"), "回滚不得删除整张 trade_post");
    }
}