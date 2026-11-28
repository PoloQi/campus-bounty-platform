package com.campus.bounty.dispute;

import java.math.BigDecimal;

/**
 * 小法庭测试用的规则集。
 *
 * <p>为什么不用 RuleCatalogBootstrap 那 17 条：那套是生产口径，会随业务调整而变，
 * 测试断言写死在 50% 上就迟早会红。这里给一组只服务测试的最小规则集。
 *
 * <p>调用方必须 {@code @Transactional}，否则 deleteAll 会把整个上下文的规则清掉。
 */
final class RuleFixtures {
    private RuleFixtures() {
    }

    static void seedJuryRules(RuleCatalogRepository repository) {
        repository.deleteAll();
        repository.flush();
        seed(repository, "MISMATCH_MAJOR", "MISMATCH", DamageLevel.MAJOR, RuleParty.ANY,
                Liability.SELLER, "0.50");
        seed(repository, "QUALITY_MAJOR", "QUALITY", DamageLevel.MAJOR, RuleParty.ANY,
                Liability.SELLER, "0.50");
        seed(repository, "LATE_MODERATE", "LATE", DamageLevel.MODERATE, RuleParty.ANY,
                Liability.SELLER, "0.30");
        seed(repository, "NO_SHOW_SELLER", "NO_SHOW", DamageLevel.MODERATE, RuleParty.SELLER,
                Liability.SELLER, "0.20");
        seed(repository, "NO_SHOW_BUYER", "NO_SHOW", DamageLevel.MODERATE, RuleParty.BUYER,
                Liability.BUYER, "0.80");
    }

    private static void seed(RuleCatalogRepository repository, String code, String reason,
                             DamageLevel damage, RuleParty party, Liability liability, String ratio) {
        RuleCatalog rule = new RuleCatalog();
        rule.setRuleCode(code);
        rule.setReasonCode(reason);
        rule.setDamageLevel(damage);
        rule.setPartyRole(party);
        rule.setDefaultLiability(liability);
        rule.setDefaultRatio(new BigDecimal(ratio));
        rule.setFactors("测试要素");
        rule.setEnabled(true);
        repository.save(rule);
    }
}
