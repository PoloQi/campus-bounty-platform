package com.campus.bounty.subscription;

import com.campus.bounty.support.MigrationSqlAssert;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 订阅迁移契约：H2 照实体建表，列名写错只有这里能发现 */
class MigrationContractSubscriptionTest {
    private static final Path MIGRATIONS = Path.of("src/main/resources/db/migrations");
    private static final Path FORWARD = MIGRATIONS.resolve("2026-11-29-s7-subscription.sql");
    private static final Path ROLLBACK = MIGRATIONS.resolve("2026-11-29-s7-subscription-rollback.sql");

    @Test
    void subscription_table_matches_entity() throws IOException {
        String sql = MigrationSqlAssert.read(FORWARD);
        Set<String> tables = MigrationSqlAssert.createdTables(sql);

        assertTrue(tables.contains("t_bounty_subscription"));
        MigrationSqlAssert.assertColumnsMatch(BountySubscription.class, sql);
        assertTrue(sql.contains("idx_subscription_user"), "按用户取启用中的订阅需要索引");
    }

    @Test
    void digest_table_matches_entity() throws IOException {
        String sql = MigrationSqlAssert.read(FORWARD);

        assertTrue(MigrationSqlAssert.createdTables(sql).contains("t_subscription_digest"));
        MigrationSqlAssert.assertColumnsMatch(SubscriptionDigest.class, sql);
        assertTrue(sql.contains("uk_subscription_digest"), "一天一条靠唯一键兜底");
    }

    @Test
    void script_is_idempotent_and_rollback_is_narrow() throws IOException {
        String sql = MigrationSqlAssert.read(FORWARD);
        String rollback = MigrationSqlAssert.read(ROLLBACK);

        assertTrue(sql.contains("CREATE TABLE IF NOT EXISTS"), "建表必须可重跑");
        assertTrue(sql.contains("information_schema.STATISTICS"), "建索引前必须判存在");
        assertFalse(sql.contains("ALTER TABLE trade_post"), "订阅不改交易帖");
        assertTrue(rollback.contains("DROP TABLE IF EXISTS t_bounty_subscription"));
        assertFalse(rollback.contains("DROP TABLE t_notification"), "回滚不得删除通知表");
    }
}
