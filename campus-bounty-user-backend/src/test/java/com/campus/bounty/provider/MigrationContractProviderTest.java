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
    private static final Path BILLING_AND_COVER =
            Path.of("src/main/resources/db/migrations/2026-12-07-service-billing-cover.sql");
    private static final Path PER_ITEM =
            Path.of("src/main/resources/db/migrations/2026-12-09-service-per-item.sql");

    private static String upSql() throws IOException {
        return MigrationSqlAssert.read(FORWARD) + "\n"
                + MigrationSqlAssert.read(BILLING_AND_COVER) + "\n"
                + MigrationSqlAssert.read(PER_ITEM);
    }

    @Test
    void provider_table_covers_every_entity_column() throws IOException {
        MigrationSqlAssert.assertColumnsMatch(ServiceProvider.class, upSql());
    }

    @Test
    void slot_table_covers_every_entity_column() throws IOException {
        MigrationSqlAssert.assertColumnsMatch(ServiceSlot.class, upSql());
    }

    @Test
    void billing_mode_cover_url_and_item_count_are_contracted() throws IOException {
        String sql = upSql();
        MigrationSqlAssert.assertColumnsCovered(com.campus.bounty.trade.TradePost.class,
                java.util.List.of("billing_mode"), sql);
        MigrationSqlAssert.assertColumnsCovered(ServiceProvider.class,
                java.util.List.of("cover_url"), sql);
        // 按件计价的件数必须真的有一列可落：只靠 amount 反推，改价之后就再也对不上
        MigrationSqlAssert.assertColumnsCovered(com.campus.bounty.trade.TradeOrder.class,
                java.util.List.of("item_count"), sql);
        assertTrue(sql.contains("'FIXED_SLOT'"));
    }

    @Test
    void per_item_rollback_retires_the_mode_before_dropping_the_column() throws IOException {
        String rollback = MigrationSqlAssert.read(Path.of(
                "src/main/resources/db/migrations/2026-12-09-service-per-item-rollback.sql"));
        // 先改回预约固定价再删列：留着 PER_ITEM 帖子却没有件数列，下单必然失败
        assertTrue(rollback.indexOf("SET billing_mode = 'FIXED_SLOT'")
                < rollback.indexOf("DROP COLUMN item_count"));
    }

    /**
     * 档期修复脚本是数据脚本，无法在 H2 上执行，只能对照关键约束：
     * 只补「没有未来档期」的在售服务、不与已有档期重叠、可重复执行、回滚只删自己补的。
     */
    @Test
    void slot_backfill_is_idempotent_and_scoped_to_services_without_future_slots() throws IOException {
        String sql = MigrationSqlAssert.read(Path.of(
                "src/main/resources/db/migrations/2026-12-07-service-slot-backfill.sql"));
        assertTrue(sql.contains("INSERT IGNORE"), "重复执行不能插出重复档期");
        assertTrue(sql.contains("NOT EXISTS"), "必须排除已有未来档期/重叠时段的帖子");
        assertTrue(sql.contains("s.start_at > NOW()"));
        // 只补按档期成交的服务：直购与按件计价补了也没有入口会用到
        assertTrue(sql.contains("IN ('FIXED_SLOT', 'HOURLY_SLOT')"), "直购与按件计价不该被补档期");
        assertTrue(sql.contains("@repair_tag"), "回滚要能靠标记精确删除");

        String rollback = MigrationSqlAssert.read(Path.of(
                "src/main/resources/db/migrations/2026-12-07-service-slot-backfill-rollback.sql"));
        assertTrue(rollback.contains("order_id IS NULL"), "已售出的档期不能删");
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
