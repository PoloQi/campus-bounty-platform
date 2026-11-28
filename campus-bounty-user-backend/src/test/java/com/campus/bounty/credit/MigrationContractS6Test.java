package com.campus.bounty.credit;

import com.campus.bounty.user.User;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.campus.bounty.support.MigrationSqlAssert.assertColumnsMatch;
import static com.campus.bounty.support.MigrationSqlAssert.createdTables;
import static com.campus.bounty.support.MigrationSqlAssert.declaredColumns;
import static com.campus.bounty.support.MigrationSqlAssert.read;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S6 迁移契约。
 *
 * <p>只断言「本脚本已经建出的东西」与「本 Task 已存在的实体」。
 * {@code Review} 的 14 列映射在 Task 1 补、{@code TradeOrder.dueAt} 在 Task 5 补，
 * 现在断言实体侧只会留下一笔红提交——那既挡不住问题，也污染了「每个 Task 结束必须全绿」。
 */
class MigrationContractS6Test {
    private static final Path MIGRATIONS = Path.of("src/main/resources/db/migrations");
    private static final Path FORWARD = MIGRATIONS.resolve("2026-11-26-s6-credit.sql");
    private static final Path ROLLBACK = MIGRATIONS.resolve("2026-11-26-s6-credit-rollback.sql");

    private static final List<String> REVIEW_COLUMNS = List.of(
            "score", "score_quality", "score_speed", "score_attitude", "tags", "images",
            "status", "weight", "flags", "reply", "replied_at", "reply_edit_count",
            "append_content", "appended_at");

    @Test
    void forward_script_declares_every_new_review_column() throws IOException {
        String sql = read(FORWARD);

        for (String column : REVIEW_COLUMNS) {
            assertTrue(sql.contains(column), "迁移脚本没有声明 t_review." + column);
        }
        assertTrue(sql.contains("idx_review_scoring"),
                "口碑分批量重算按 (to_user_id, created_at) 取数，缺索引会在 2 连接库上退化成扫描");
    }

    @Test
    void review_score_column_stays_null_for_legacy_rows() throws IOException {
        String sql = read(FORWARD);

        // 这一条挡住规划文档 §6.5 的 NOT NULL DEFAULT 5：
        // 历史一句话评价没有星级，填 5 分等于平台替用户编造一次满分评价
        assertTrue(Pattern.compile("(?i)score\\s+TINYINT\\s+NULL").matcher(sql).find(),
                "score 必须可空且无默认值，否则历史评价会被当成五星虚增口碑分");
        assertFalse(Pattern.compile("(?i)\\bscore\\s+TINYINT\\s+NOT\\s+NULL").matcher(sql).find(),
                "score 一旦出现 NOT NULL，历史行就会被补成满分");
    }

    @Test
    void multi_column_alter_raises_group_concat_max_len_first() throws IOException {
        String sql = read(FORWARD);

        // 14 列的合成串会超过 GROUP_CONCAT 默认 1024 字节上限，
        // 被静默截断后 ALTER 要么语法错误、要么少建几列，而少建的列只在生产启动时才炸
        // 必须先剥掉注释行：脚本自己的说明文字里就出现过 "ADD COLUMN"，
        // 按原文找下标会把顺序判反，让这条断言毫无价值
        String statements = withoutCommentLines(sql);
        int raise = statements.indexOf("group_concat_max_len");
        int firstAlter = statements.indexOf("ADD COLUMN");
        assertTrue(raise >= 0, "缺少 group_concat_max_len 设置");
        assertTrue(firstAlter >= 0, "脚本里没有合成 ADD COLUMN 串");
        assertTrue(raise < firstAlter, "必须先调大 group_concat_max_len，再合成 ADD COLUMN 串");
    }

    private String withoutCommentLines(String sql) {
        return sql.lines().filter(line -> !line.stripLeading().startsWith("--")).collect(Collectors.joining("\n"));
    }

    @Test
    void user_credit_entity_matches_migration() throws IOException {
        assertColumnsMatch(UserCredit.class, read(FORWARD));
    }

    @Test
    void credit_event_entity_matches_migration() throws IOException {
        assertColumnsMatch(CreditEvent.class, read(FORWARD));
    }

    @Test
    void rollback_drops_everything_the_forward_script_creates() throws IOException {
        String forward = read(FORWARD);
        String rollback = read(ROLLBACK);

        for (String table : createdTables(forward)) {
            assertTrue(rollback.contains("DROP TABLE IF EXISTS " + table),
                    "回滚脚本没有删掉正向脚本建出的表 " + table);
        }
        for (String column : REVIEW_COLUMNS) {
            assertTrue(rollback.contains("'" + column + "'") || rollback.contains(column),
                    "回滚脚本遗漏了列 " + column);
        }
        assertTrue(rollback.contains("due_at"), "回滚脚本要删 trade_order.due_at");
    }

    @Test
    void rollback_keeps_the_columns_it_did_not_create() throws IOException {
        String rollback = read(ROLLBACK);

        // 既有 6 列属于 S1-S3 的 schema.sql，被回滚删掉就是删用户数据
        for (String untouched : List.of("order_id", "from_user_id", "to_user_id", "content")) {
            assertFalse(rollback.contains("DROP COLUMN " + untouched),
                    "回滚脚本越界删除了既有列 " + untouched);
        }
        assertTrue(rollback.contains("'t_rule_catalog'") || rollback.contains("t_rule_catalog"),
                "回滚末尾要断言 S5 资产未被波及");
    }

    @Test
    void t_user_credit_score_is_not_mapped_anywhere() {
        // 真值只有一个：t_user_credit.credit_score。
        // 这一列在 S4 建好但从未有读者，一旦有人把它接上 User 实体，
        // 就会出现「两列不一致时信谁」——那没有干净答案。
        assertFalse(declaredColumns(User.class).contains("credit_score"),
                "User 实体不得映射 t_user.credit_score，信用真值在 t_user_credit");
    }

    @Test
    void snapshot_rows_are_backfilled_idempotently() throws IOException {
        String sql = read(FORWARD);

        // 看板与批量重算都依赖「t_user_credit 行数 == t_user 行数」，
        // 只靠注册事务建行管不住存量用户；NOT EXISTS 让重跑不会重置已有分数
        assertTrue(sql.contains("INSERT INTO t_user_credit"), "缺少存量用户的快照补行");
        assertTrue(sql.contains("WHERE NOT EXISTS"), "补行必须幂等，不能覆盖已算出的分数");
    }

    @Test
    void user_default_change_is_guarded_on_column_existence() throws IOException {
        String sql = read(FORWARD);

        // schema.sql 里没有 credit_score（它由 S4 脚本添加），
        // 不先判存在就 ALTER，只跑过 schema.sql 的新库会在这一句中断
        assertTrue(sql.contains("@has_user_credit_col"),
                "改 t_user.credit_score 默认值前必须先判列是否存在");
    }
}
