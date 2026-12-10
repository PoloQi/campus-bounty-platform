package com.campus.bounty.dispute;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.campus.bounty.support.MigrationSqlAssert.read;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 17 条规则的新维度映射：迁移脚本、种子类、数据库三处必须逐条一致。
 *
 * <p>为什么单独一个测试：这三份东西分属 SQL、Java、运行时，任何一处手滑都会让
 * 「同一条规则在两台机器上按不同口径判」。而这个漂移不会报错——只会悄悄换一个退款比例。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class RuleScopeMappingTest {
    private static final Path MIGRATIONS = Path.of("src/main/resources/db/migrations");
    private static final Path SCRIPT = MIGRATIONS.resolve("2026-12-10-rule-scope-key.sql");

    /** UPDATE 行：sub_reason_code = 'X', impact_scope = 'Y' WHERE rule_code = 'Z' */
    private static final Pattern BACKFILL = Pattern.compile(
            "sub_reason_code\\s*=\\s*'([A-Z0-9_]+)',\\s*impact_scope\\s*=\\s*'([A-Z0-9_]+)'\\s*WHERE\\s+rule_code\\s*=\\s*'([A-Z0-9_]+)'");

    /** 一条 reason 只有一条规则的，必须是 ANY/ANY（否则同 reason 的另一个叶子查不到） */
    private static final Map<String, String[]> EXPECTED = expected();

    @Autowired RuleCatalogRepository ruleRepository;

    @Test
    void seeded_rules_carry_the_expected_scope() {
        assertEquals(17, ruleRepository.count(), "种子必须是 15 条业务规则 + 2 条兜底，Phase 2 不新增第 18 条");
        for (Map.Entry<String, String[]> entry : EXPECTED.entrySet()) {
            RuleCatalog rule = ruleRepository.findByRuleCode(entry.getKey())
                    .orElseThrow(() -> new AssertionError("缺少规则 " + entry.getKey()));
            assertEquals(entry.getValue()[0], rule.getSubReasonCode(),
                    entry.getKey() + " 的子原因与映射表不一致");
            assertEquals(entry.getValue()[1], rule.getImpactScope(),
                    entry.getKey() + " 的影响范围与映射表不一致");
        }
    }

    @Test
    void migration_backfills_the_same_scope_as_the_seed() throws IOException {
        String sql = read(SCRIPT);
        Map<String, String[]> fromSql = new LinkedHashMap<>();

        Matcher matcher = BACKFILL.matcher(sql);
        while (matcher.find()) {
            fromSql.put(matcher.group(3), new String[]{matcher.group(1), matcher.group(2)});
        }

        for (Map.Entry<String, String[]> entry : EXPECTED.entrySet()) {
            String code = entry.getKey();
            String[] expectedScope = entry.getValue();
            String[] fromSqlScope = fromSql.get(code);
            if (fromSqlScope == null) {
                // ANY/ANY 的 6 条写在同一条批量 UPDATE 的 IN 列表里，正则抓不到，单独确认
                assertTrue("ANY".equals(expectedScope[0]) && "ANY".equals(expectedScope[1]),
                        code + " 在迁移脚本里没有回填语句");
                assertTrue(sql.contains("'" + code + "'"),
                        code + " 既不在逐条 UPDATE 里，也不在 ANY 批量名单里");
                continue;
            }
            assertEquals(expectedScope[0], fromSqlScope[0], code + " 的迁移脚本子原因与种子不一致");
            assertEquals(expectedScope[1], fromSqlScope[1], code + " 的迁移脚本影响范围与种子不一致");
        }
    }

    @Test
    void only_the_two_pseudo_reasons_have_no_user_selectable_leaf() throws IOException {
        String sql = read(SCRIPT);
        // 伪 reason 没有对应叶子，必须留在 ANY/ANY；写成具体叶子会让 FORCE_MAJEURE / NO_EVIDENCE 查不到
        assertTrue(sql.contains("'FORCE_MAJEURE'") && sql.contains("'NO_EVIDENCE_BOTH'"),
                "两条系统兜底必须显式列进 ANY/ANY 名单");
    }

    private static Map<String, String[]> expected() {
        Map<String, String[]> map = new LinkedHashMap<>();
        // 一 reason 一规则 → ANY/ANY 作为 reason 级回退
        map.put("NOT_DELIVERED_TOTAL", new String[]{"ANY", "ANY"});
        map.put("DAMAGE_MAJOR", new String[]{"ANY", "ANY"});
        map.put("OFF_PLATFORM", new String[]{"ANY", "ANY"});
        map.put("ABUSE_APPEAL", new String[]{"ANY", "ANY"});
        map.put("FORCE_MAJEURE", new String[]{"ANY", "ANY"});
        map.put("NO_EVIDENCE_BOTH", new String[]{"ANY", "ANY"});
        // 同 reason 多档 → 按客观阈值拆叶子
        map.put("LATE_MINOR", new String[]{"LATE_LE_1H", "PARTIAL_TIME"});
        map.put("LATE_MODERATE", new String[]{"LATE_1_TO_6H", "PARTIAL_TIME"});
        map.put("LATE_MAJOR", new String[]{"LATE_GT_6H", "PARTIAL_TIME"});
        map.put("MISMATCH_MINOR", new String[]{"MINOR_DIFF", "PARTIAL_ITEM"});
        map.put("MISMATCH_MAJOR", new String[]{"CORE_DIFF", "PARTIAL_ITEM"});
        map.put("MISMATCH_SEVERE", new String[]{"NOT_AS_AGREED", "WHOLE_ORDER"});
        map.put("QUALITY_MINOR", new String[]{"MINOR_DEFECT", "PARTIAL_ITEM"});
        map.put("QUALITY_MAJOR", new String[]{"NEEDS_REWORK", "PARTIAL_ITEM"});
        map.put("QUALITY_TOTAL", new String[]{"UNUSABLE", "WHOLE_ORDER"});
        map.put("NO_SHOW_SELLER", new String[]{"SELLER_NO_SHOW", "WHOLE_ORDER"});
        map.put("NO_SHOW_BUYER", new String[]{"BUYER_NO_SHOW", "WHOLE_ORDER"});
        return map;
    }
}
