package com.campus.bounty.dispute;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 唯一键换代的语义验证：从「reason × damage × party」换成
 * 「reason × sub × impact × party」。
 *
 * <p>不直接查 information_schema：H2 与 MySQL 的索引视图字段名不同，
 * 直接断言插入行为更稳，也更接近真实约束——约束的意义本来就是「哪些行不能同时存在」。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class RuleScopeKeyTest {
    @Autowired RuleCatalogRepository ruleRepository;

    @Test
    void new_key_allows_two_leaves_with_the_same_damage() {
        // 旧键（reason+damage+party）会拒绝这两行；新键允许：
        // 同一事由同一严重度下，不同情形本来就是不同的规则
        insert("SCOPE_A_SHORT", "SCOPE_TEST_A", "S_A", "PARTIAL_TIME", DamageLevel.MODERATE);
        insert("SCOPE_A_LONG", "SCOPE_TEST_A", "S_B", "PARTIAL_TIME", DamageLevel.MODERATE);

        assertEquals(2, ruleRepository.findAll().stream()
                .filter(rule -> "SCOPE_TEST_A".equals(rule.getReasonCode()))
                .count());
    }

    @Test
    void rows_differing_only_by_damage_are_rejected() {
        // damage 已经退出身份维度：同 reason × sub × impact × party 只能有一行，
        // 否则 findFirst 会按插入顺序随机挑一条，同一个案子两次建议给出两个比例
        insert("SCOPE_B_MINOR", "SCOPE_TEST_B", "S_A", "PARTIAL_ITEM", DamageLevel.MINOR);

        assertThrows(DataIntegrityViolationException.class,
                () -> insert("SCOPE_B_MAJOR", "SCOPE_TEST_B", "S_A", "PARTIAL_ITEM", DamageLevel.MAJOR),
                "只差 damage 的两行必须被拒绝");
    }

    @Test
    void same_scope_with_different_party_is_allowed() {
        // party 仍在身份里：爽约的买卖双方版本各占一行
        insert("SCOPE_C_SELLER", "SCOPE_TEST_C", "S_A", "WHOLE_ORDER", DamageLevel.MODERATE, RuleParty.SELLER);
        insert("SCOPE_C_BUYER", "SCOPE_TEST_C", "S_A", "WHOLE_ORDER", DamageLevel.MODERATE, RuleParty.BUYER);

        assertEquals(2, ruleRepository.findAll().stream()
                .filter(rule -> "SCOPE_TEST_C".equals(rule.getReasonCode()))
                .count());
    }

    private void insert(String code, String reason, String sub, String impact, DamageLevel damage) {
        insert(code, reason, sub, impact, damage, RuleParty.ANY);
    }

    private void insert(String code, String reason, String sub, String impact,
                        DamageLevel damage, RuleParty party) {
        RuleCatalog rule = new RuleCatalog();
        rule.setRuleCode(code);
        rule.setReasonCode(reason);
        rule.setSubReasonCode(sub);
        rule.setImpactScope(impact);
        rule.setDamageLevel(damage);
        rule.setPartyRole(party);
        rule.setDefaultLiability(Liability.SELLER);
        rule.setDefaultRatio(new BigDecimal("0.40"));
        rule.setFactors("唯一键测试");
        rule.setEnabled(true);
        ruleRepository.saveAndFlush(rule);
    }
}
