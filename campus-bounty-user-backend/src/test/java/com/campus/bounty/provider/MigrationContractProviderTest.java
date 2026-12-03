package com.campus.bounty.provider;

import com.campus.bounty.support.MigrationSqlAssert;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 迁移脚本与实体的一致性断言。
 *
 * <p>H2 的 create-drop 照着实体建表，所以「实体列名写错」在功能测试里永远发现不了，
 * 一到生产 {@code ddl-auto=validate} 才炸在启动阶段。这里读脚本逐列对照，
 * 把这类错误挪回构建期。
 */
class MigrationContractProviderTest {
    private static final Path FORWARD = Path.of("src/main/resources/db/migrations/2026-12-01-service-provider.sql");
    private static final Path ROLLBACK =
            Path.of("src/main/resources/db/migrations/2026-12-01-service-provider-rollback.sql");

    @Test
    void provider_table_covers_every_entity_column() throws IOException {
        String sql = MigrationSqlAssert.read(FORWARD);
        MigrationSqlAssert.assertColumnsMatch(ServiceProvider.class, sql);
    }

    @Test
    void slot_table_covers_every_entity_column() throws IOException {
        String sql = MigrationSqlAssert.read(FORWARD);
        MigrationSqlAssert.assertColumnsMatch(ServiceSlot.class, sql);
    }

    @Test
    void forward_script_creates_exactly_the_two_new_tables() throws IOException {
        String sql = MigrationSqlAssert.read(FORWARD);
        assertEquals(Set.of("t_service_provider", "t_service_slot"), MigrationSqlAssert.createdTables(sql));
    }

    @Test
    void rollback_drops_both_tables_and_keeps_business_tables() throws IOException {
        String rollback = MigrationSqlAssert.read(ROLLBACK);
        assertTrue(rollback.contains("DROP TABLE IF EXISTS t_service_slot"));
        assertTrue(rollback.contains("DROP TABLE IF EXISTS t_service_provider"));
        // 回滚只删自己建的表：订单、帖子、钱包一个都不能动
        assertTrue(!rollback.contains("DROP TABLE IF EXISTS trade_post"));
        assertTrue(!rollback.contains("DROP TABLE IF EXISTS trade_order"));
        assertTrue(!rollback.contains("DROP TABLE IF EXISTS wallet"));
    }

    @Test
    void forward_script_backfills_existing_service_publishers() throws IOException {
        String sql = MigrationSqlAssert.read(FORWARD);
        // 存量服务的发布者必须补 APPROVED，否则上线当天全站服务同时失效
        assertTrue(sql.contains("INSERT INTO t_service_provider"));
        assertTrue(sql.contains("'APPROVED'"));
        assertTrue(sql.contains("WHERE p.type = 'SERVICE'"));
    }
}
