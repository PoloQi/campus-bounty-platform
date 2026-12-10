package com.campus.bounty.dispute;

import com.campus.bounty.common.BizException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 事实 → 旧判责档位的派生，以及原因树的校验。
 *
 * <p>这个测试是 Phase 1 的生命线：它保证用户<b>不会</b>创建出一张「能协商、不能升级」的退款单。
 * 只要某个可选子原因派生出的档位在该事由下没有规则，用户就会在协商失败后发现
 * 平台介入的入口是死的——而且他没有任何办法绕过。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class ClaimImpactResolverTest {
    @Autowired ClaimImpactResolver resolver;
    @Autowired RuleSuggestionService ruleSuggestionService;

    @Test
    void every_selectable_leaf_derives_a_concrete_damage_with_a_rule() {
        for (SubReasonCode sub : SubReasonCode.userSelectable()) {
            // OTHER 现状没有规则行：可协商、不可升级，是明确的产品口径，不参与这条不变量
            if (sub == SubReasonCode.OTHER) {
                continue;
            }
            for (ImpactScope impact : sub.allowedImpacts()) {
                DamageLevel damage = resolver.deriveDamage(sub.parent(), sub, impact);
                assertNotEquals(DamageLevel.ANY, damage, sub + "/" + impact + " 派生出了规则通配值");
                assertTrue(ruleSuggestionService.hasRule(sub.parent(), sub, impact, damage),
                        () -> sub + "/" + impact + " 派生 " + damage + " 后没有可用规则，用户将无法升级争议");
                // hasRule 说有，matchFor 就必须真的拿得到一条 —— 两个判断共用同一批行和同一组谓词
                assertNotNull(ruleSuggestionService.matchFor(sub.parent(), sub, impact,
                                damage, RuleParty.ANY).ruleCode(),
                        sub + "/" + impact + " 能受理却查不出规则");
            }
        }
    }

    @Test
    void legacy_two_arg_has_rule_still_answers_for_old_cases() {
        // 旧案件没有子原因：两参重载必须继续可用，且语义仍是「任一 party_role 有规则即算有」
        assertTrue(ruleSuggestionService.hasRule(ReasonCode.NO_SHOW, DamageLevel.MODERATE),
                "NO_SHOW 只有买卖双方版本，按某一方查会误判为无规则");
        assertTrue(ruleSuggestionService.hasRule(ReasonCode.QUALITY, DamageLevel.MAJOR));
        assertFalse(ruleSuggestionService.hasRule(ReasonCode.OTHER, DamageLevel.MODERATE));
    }

    @Test
    void safety_issue_stays_on_the_major_rule() {
        // DAMAGE 目前只有一条 MAJOR 规则；映射到 SEVERE 会让 hasRule 失败
        assertEquals(DamageLevel.MAJOR,
                resolver.deriveDamage(ReasonCode.DAMAGE, SubReasonCode.SAFETY_ISSUE, ImpactScope.EXTRA_LOSS));
        assertTrue(ruleSuggestionService.hasRule(ReasonCode.DAMAGE, DamageLevel.MAJOR));
        assertFalse(ruleSuggestionService.hasRule(ReasonCode.DAMAGE, DamageLevel.SEVERE));
    }

    @Test
    void off_platform_and_abuse_hit_the_any_damage_rule() {
        // 这两条规则 damage_level 是 ANY；精确查询为 false 不代表「无规则」
        assertEquals(DamageLevel.MODERATE,
                resolver.deriveDamage(ReasonCode.OFF_PLATFORM, SubReasonCode.PRIVATE_TRADE, ImpactScope.WHOLE_ORDER));
        assertTrue(ruleSuggestionService.hasRule(ReasonCode.OFF_PLATFORM, DamageLevel.MODERATE),
                "hasRule 必须和 matchFor 用同一种回退，否则会出现「能立案、判不了」");
        assertTrue(ruleSuggestionService.hasRule(ReasonCode.ABUSE, DamageLevel.MODERATE));
    }

    @Test
    void other_derives_by_impact_but_has_no_rule() {
        assertEquals(DamageLevel.MODERATE,
                resolver.deriveDamage(ReasonCode.OTHER, SubReasonCode.OTHER, ImpactScope.PARTIAL_ITEM));
        assertEquals(DamageLevel.MODERATE,
                resolver.deriveDamage(ReasonCode.OTHER, SubReasonCode.OTHER, null));
        assertEquals(DamageLevel.TOTAL,
                resolver.deriveDamage(ReasonCode.OTHER, SubReasonCode.OTHER, ImpactScope.WHOLE_ORDER));
        // 不为了兜底凭空补一条 0% / 50% 的规则：那等于发明业务口径
        assertFalse(ruleSuggestionService.hasRule(ReasonCode.OTHER, DamageLevel.MODERATE));
    }

    @Test
    void derivation_never_returns_the_wildcard() {
        for (SubReasonCode sub : SubReasonCode.values()) {
            if (sub == SubReasonCode.UNSPECIFIED) {
                continue;
            }
            for (ImpactScope impact : ImpactScope.values()) {
                if (!sub.allowedImpacts().contains(impact)) {
                    continue;
                }
                assertNotEquals(DamageLevel.ANY, resolver.deriveDamage(sub.parent(), sub, impact));
            }
        }
    }

    @Test
    void sub_reason_falls_back_to_the_default_leaf_and_rejects_cross_reason_values() {
        assertEquals(SubReasonCode.MINOR_DEFECT,
                resolver.resolveSubReason(ReasonCode.QUALITY, null), "旧客户端没给子原因时取该事由的第一个叶子");
        assertEquals(SubReasonCode.LATE_GT_6H, resolver.resolveSubReason(ReasonCode.LATE, "late_gt_6h"));

        BizException mismatch = assertThrows(BizException.class,
                () -> resolver.resolveSubReason(ReasonCode.QUALITY, "LATE_GT_6H"));
        assertTrue(mismatch.getMessage().contains("不属于"));

        assertThrows(BizException.class, () -> resolver.resolveSubReason(ReasonCode.QUALITY, "NOT_A_CODE"));
        // 派生器自己也守一道：不允许把别的事由的叶子折算成档位
        assertThrows(BizException.class,
                () -> resolver.deriveDamage(ReasonCode.QUALITY, SubReasonCode.LATE_GT_6H, ImpactScope.PARTIAL_TIME));
    }

    @Test
    void impact_must_be_allowed_by_the_leaf() {
        BizException error = assertThrows(BizException.class,
                () -> resolver.resolveImpact("WHOLE_ORDER", SubReasonCode.NEEDS_REWORK));
        assertTrue(error.getMessage().contains("影响范围"));

        assertEquals(ImpactScope.PARTIAL_ITEM, resolver.resolveImpact(null, SubReasonCode.NEEDS_REWORK));
        assertEquals(ImpactScope.EXTRA_LOSS, resolver.resolveImpact(null, SubReasonCode.ITEM_DAMAGED));
        assertEquals(ImpactScope.WHOLE_ORDER, resolver.resolveImpact(null, SubReasonCode.UNSPECIFIED));
        // ANY 是规则通配值，不接受用户提交
        assertThrows(BizException.class, () -> resolver.resolveImpact("ANY", SubReasonCode.NEEDS_REWORK));
    }

    @Test
    void role_and_stage_rules_match_the_product_scope() {
        // 谁没到场只能由另一方提出：让申请人自选「我没到场」等于让他主动认责
        assertThrows(BizException.class, () -> resolver.validateSelection(ReasonCode.NO_SHOW,
                SubReasonCode.SELLER_NO_SHOW, ImpactScope.WHOLE_ORDER, PartyRole.SELLER, false));
        assertThrows(BizException.class, () -> resolver.validateSelection(ReasonCode.NO_SHOW,
                SubReasonCode.BUYER_NO_SHOW, ImpactScope.WHOLE_ORDER, PartyRole.BUYER, false));
        assertThrows(BizException.class, () -> resolver.validateSelection(ReasonCode.ABUSE,
                SubReasonCode.ABUSE, ImpactScope.WHOLE_ORDER, PartyRole.BUYER, false));

        resolver.validateSelection(ReasonCode.NO_SHOW, SubReasonCode.SELLER_NO_SHOW,
                ImpactScope.WHOLE_ORDER, PartyRole.BUYER, false);
        resolver.validateSelection(ReasonCode.NO_SHOW, SubReasonCode.BUYER_NO_SHOW,
                ImpactScope.WHOLE_ORDER, PartyRole.SELLER, false);

        // 已完成的订单谈不上「没交付 / 迟到 / 没到场」
        assertThrows(BizException.class, () -> resolver.validateSelection(ReasonCode.LATE,
                SubReasonCode.LATE_GT_6H, ImpactScope.PARTIAL_TIME, PartyRole.BUYER, true));
        resolver.validateSelection(ReasonCode.QUALITY, SubReasonCode.NEEDS_REWORK,
                ImpactScope.PARTIAL_ITEM, PartyRole.BUYER, true);

        // 影响范围必须在叶子允许的集合里
        assertThrows(BizException.class, () -> resolver.validateSelection(ReasonCode.QUALITY,
                SubReasonCode.UNUSABLE, ImpactScope.PARTIAL_ITEM, PartyRole.BUYER, false));
    }

    @Test
    void remedy_only_accepts_the_two_money_options() {
        assertEquals(RemedyType.FULL_REFUND, resolver.resolveRemedy("FULL_REFUND"));
        assertEquals(null, resolver.resolveRemedy(null));
        assertThrows(BizException.class, () -> resolver.resolveRemedy("REDO"));
        assertThrows(BizException.class, () -> resolver.resolveRemedy("COMPENSATE"));
    }

    @Test
    void user_selectable_excludes_the_legacy_placeholder() {
        assertFalse(SubReasonCode.userSelectable().contains(SubReasonCode.UNSPECIFIED));
        for (ReasonCode reason : ReasonCode.values()) {
            assertFalse(SubReasonCode.selectableFor(reason).isEmpty(), reason + " 没有任何可选子原因");
        }
    }
}
