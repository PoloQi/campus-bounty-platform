package com.campus.bounty.trade;

import com.campus.bounty.support.MigrationSqlAssert;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 邀请状态迁移契约：三列、两个索引、一张屏蔽表、一次幂等回填 */
class MigrationContractInviteStateTest {
    private static final Path MIGRATIONS = Path.of("src/main/resources/db/migrations");
    private static final Path FORWARD = MIGRATIONS.resolve("2026-11-29-s7-invite-state.sql");
    private static final Path ROLLBACK = MIGRATIONS.resolve("2026-11-29-s7-invite-state-rollback.sql");

    @Test
    void trade_post_gains_invite_columns() throws IOException {
        String sql = MigrationSqlAssert.read(FORWARD);

        MigrationSqlAssert.assertColumnsCovered(TradePost.class,
                List.of("invite_status", "invite_read_at", "invite_expire_at"), sql);
        assertTrue(sql.contains("idx_trade_post_invite_pending"), "过期扫描需要 (status, expire_at) 索引");
        assertTrue(sql.contains("idx_trade_post_publisher_created"), "当日配额需要 (publisher, created_at) 索引");
    }

    @Test
    void block_table_matches_entity() throws IOException {
        String sql = MigrationSqlAssert.read(FORWARD);

        assertTrue(MigrationSqlAssert.createdTables(sql).contains("t_invite_block"));
        MigrationSqlAssert.assertColumnsMatch(InviteBlock.class, sql);
        assertTrue(sql.contains("uk_invite_block"), "同一对关系只能屏蔽一次");
    }

    @Test
    void backfill_is_idempotent_and_only_touches_invited_posts() throws IOException {
        String sql = MigrationSqlAssert.read(FORWARD);

        assertTrue(sql.contains("invite_status IS NULL"), "回填必须只处理尚未回填的行");
        assertTrue(sql.contains("invited_seller_id IS NOT NULL"), "公开帖不能被回填成邀请");
        assertTrue(sql.contains("information_schema.COLUMNS"), "加列前必须判存在");
        assertFalse(sql.contains("DROP TABLE trade_post"));
        assertFalse(sql.contains("DELETE FROM trade_post"), "迁移不得删帖");
    }

    @Test
    void rollback_keeps_invited_seller_id() throws IOException {
        String rollback = MigrationSqlAssert.read(ROLLBACK);

        assertTrue(rollback.contains("DROP TABLE IF EXISTS t_invite_block"));
        assertTrue(rollback.contains("DROP COLUMN invite_status"));
        assertFalse(rollback.contains("DROP COLUMN invited_seller_id"),
                "回滚保留 invited_seller_id：定向帖仍然只有一个人能接");
        assertFalse(MigrationSqlAssert.createdTables(rollback).contains("trade_post"));
    }
}
