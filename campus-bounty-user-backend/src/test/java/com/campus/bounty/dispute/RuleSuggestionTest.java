package com.campus.bounty.dispute;

import com.campus.bounty.common.BizException;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
import com.campus.bounty.dispute.dto.RuleMatch;
import com.campus.bounty.dispute.dto.RuleSuggestion;
import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.trade.TradeOrderService;
import com.campus.bounty.trade.TradePost;
import com.campus.bounty.trade.TradePostService;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S5-02 判责建议：同一组事实必须给出同一个建议值。
 * 金额由订单金额 × 规则比例推导，release = amount - refund 保证守恒。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class RuleSuggestionTest {
    @Autowired RuleSuggestionService suggestionService;
    @Autowired RuleCatalogRepository ruleRepository;
    @Autowired DisputeCaseService caseService;
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired WalletService walletService;
    @Autowired UserService userService;

    @BeforeEach
    void seedRules() {
        // RuleCatalogBootstrap 会在启动时补齐 17 条生产种子；本测试要的是「只有这几条」。
        // flush() 不能省：Hibernate 在同一次 flush 里先插后删，直接 deleteAll + 插入会撞唯一键。
        ruleRepository.deleteAll();
        ruleRepository.flush();
        // Phase 2 起唯一键是 reason × sub × impact × party：同一事由下再用「damage 不同」区分
        // 两行是不合法的，所以这些夹具都带具体子原因，和真实种子保持同一种形状
        scoped("QUALITY_MAJOR", "QUALITY", "NEEDS_REWORK", "PARTIAL_ITEM",
                DamageLevel.MAJOR, RuleParty.ANY, Liability.SELLER, "0.50");
        scoped("QUALITY_ANY_DAMAGE", "QUALITY", "MINOR_DEFECT", "PARTIAL_ITEM",
                DamageLevel.ANY, RuleParty.ANY, Liability.SELLER, "0.10");
        scoped("NO_SHOW_BUYER", "NO_SHOW", "BUYER_NO_SHOW", "WHOLE_ORDER",
                DamageLevel.MODERATE, RuleParty.BUYER, Liability.BUYER, "0.80");
        scoped("NO_SHOW_SELLER", "NO_SHOW", "SELLER_NO_SHOW", "WHOLE_ORDER",
                DamageLevel.MODERATE, RuleParty.SELLER, Liability.SELLER, "0.20");
        scoped("MISMATCH_ROUNDING", "MISMATCH", "MINOR_DIFF", "PARTIAL_ITEM",
                DamageLevel.ANY, RuleParty.ANY, Liability.SELLER, "0.30");
        scoped("LATE_MODERATE", "LATE", "LATE_1_TO_6H", "PARTIAL_TIME",
                DamageLevel.MODERATE, RuleParty.ANY, Liability.SELLER, "0.30");
        scoped("LATE_DISABLED", "LATE", "LATE_LE_1H", "PARTIAL_TIME",
                DamageLevel.MINOR, RuleParty.ANY, Liability.SELLER, "0.10");
        ruleRepository.findByRuleCode("LATE_DISABLED").ifPresent(rule -> {
            rule.setEnabled(false);
            ruleRepository.save(rule);
        });
    }

    @Test
    void exact_rule_splits_amount_by_ratio() {
        DisputeCase dispute = dispute(ReasonCode.QUALITY, DamageLevel.MAJOR, "5.00");

        RuleSuggestion suggestion = suggestionService.suggest(dispute.getId(), DamageLevel.MAJOR, null);

        assertEquals("QUALITY_MAJOR", suggestion.getRuleCode());
        assertEquals(Liability.SELLER, suggestion.getLiability());
        assertEquals(0, suggestion.getRatio().compareTo(new BigDecimal("0.50")));
        assertEquals(0, suggestion.getRefundAmount().compareTo(new BigDecimal("2.50")));
        assertEquals(0, suggestion.getReleaseAmount().compareTo(new BigDecimal("2.50")));
    }

    @Test
    void party_role_selects_the_matching_no_show_version() {
        DisputeCase dispute = dispute(ReasonCode.NO_SHOW, DamageLevel.MODERATE, "5.00");

        RuleSuggestion buyerAtFault = suggestionService.suggest(dispute.getId(), DamageLevel.MODERATE, RuleParty.BUYER);
        RuleSuggestion sellerAtFault = suggestionService.suggest(dispute.getId(), DamageLevel.MODERATE, RuleParty.SELLER);

        assertEquals("NO_SHOW_BUYER", buyerAtFault.getRuleCode());
        assertEquals(0, buyerAtFault.getRefundAmount().compareTo(new BigDecimal("4.00")));
        assertEquals(Liability.BUYER, buyerAtFault.getLiability());
        assertEquals("NO_SHOW_SELLER", sellerAtFault.getRuleCode());
        assertEquals(0, sellerAtFault.getRefundAmount().compareTo(new BigDecimal("1.00")));
    }

    @Test
    void falls_back_to_the_any_damage_rule() {
        DisputeCase dispute = dispute(ReasonCode.QUALITY, DamageLevel.MAJOR, "5.00");

        RuleSuggestion suggestion = suggestionService.suggest(dispute.getId(), DamageLevel.MINOR, null);

        assertEquals("QUALITY_ANY_DAMAGE", suggestion.getRuleCode());
        assertEquals(0, suggestion.getRefundAmount().compareTo(new BigDecimal("0.50")));
    }

    @Test
    void refund_is_rounded_to_cents_and_release_keeps_the_total() {
        DisputeCase dispute = dispute(ReasonCode.MISMATCH, DamageLevel.MINOR, "3.00");

        RuleSuggestion suggestion = suggestionService.suggest(dispute.getId(), DamageLevel.MAJOR, null);

        assertEquals(0, suggestion.getRefundAmount().compareTo(new BigDecimal("0.90")));
        assertEquals(0, suggestion.getReleaseAmount().compareTo(new BigDecimal("2.10")));
        assertEquals(0, suggestion.getRefundAmount().add(suggestion.getReleaseAmount())
                .compareTo(new BigDecimal("3.00")));
    }

    @Test
    void unknown_combination_is_rejected_instead_of_inventing_a_ratio() {
        DisputeCase dispute = dispute(ReasonCode.QUALITY, DamageLevel.MAJOR, "5.00");
        ruleRepository.deleteAll();

        BizException error = assertThrows(BizException.class,
                () -> suggestionService.suggest(dispute.getId(), DamageLevel.MAJOR, null));

        assertTrue(error.getMessage().contains("规则"), "应提示缺少适用规则，实际：" + error.getMessage());
    }

    @Test
    void disabled_rule_is_not_used() {
        DisputeCase dispute = dispute(ReasonCode.LATE, DamageLevel.MODERATE, "5.00");

        assertThrows(BizException.class,
                () -> suggestionService.suggest(dispute.getId(), DamageLevel.MINOR, null));
    }

    // ---- Phase 2：新维度 reason × subReason × impact × party ----

    @Test
    void new_dimension_wins_over_damage_level() {
        scoped("QUALITY_UNUSABLE", "QUALITY", "UNUSABLE", "WHOLE_ORDER",
                DamageLevel.MINOR, RuleParty.ANY, Liability.SELLER, "0.55");
        DisputeCase dispute = structuredDispute(ReasonCode.QUALITY, SubReasonCode.UNUSABLE,
                ImpactScope.WHOLE_ORDER, "10.00");

        // 新维度必须优先，并且完全不理 damage —— 就算传 MINOR 也还是 0.55
        RuleSuggestion suggestion = suggestionService.suggest(dispute.getId(), DamageLevel.MINOR, null);

        assertEquals("QUALITY_UNUSABLE", suggestion.getRuleCode());
        assertEquals("UNUSABLE", suggestion.getSubReasonCode());
        assertEquals("WHOLE_ORDER", suggestion.getImpactScope());
        assertEquals(0, suggestion.getRefundAmount().compareTo(new BigDecimal("5.50")));
    }

    @Test
    void new_dimension_ignores_party_when_no_party_specific_row_exists() {
        scoped("QUALITY_UNUSABLE", "QUALITY", "UNUSABLE", "WHOLE_ORDER",
                DamageLevel.MAJOR, RuleParty.SELLER, Liability.SELLER, "0.55");
        DisputeCase dispute = structuredDispute(ReasonCode.QUALITY, SubReasonCode.UNUSABLE,
                ImpactScope.WHOLE_ORDER, "10.00");

        // 规则只登记了 SELLER 版；买方担责时按阶梯退到「忽略 party」那一级
        RuleMatch buyerAtFault = suggestionService.matchFor(dispute.getReasonCode(),
                dispute.getSubReasonCode(), dispute.getImpactScope(), DamageLevel.MAJOR, RuleParty.BUYER);

        assertEquals("QUALITY_UNUSABLE", buyerAtFault.ruleCode());
    }

    @Test
    void sub_any_row_is_hit_by_the_impact_dimension() {
        scoped("QUALITY_BY_IMPACT", "QUALITY", "ANY", "WHOLE_ORDER",
                DamageLevel.MAJOR, RuleParty.ANY, Liability.SELLER, "0.25");
        DisputeCase dispute = structuredDispute(ReasonCode.QUALITY, SubReasonCode.UNUSABLE,
                ImpactScope.WHOLE_ORDER, "10.00");

        RuleSuggestion suggestion = suggestionService.suggest(dispute.getId(), DamageLevel.TOTAL, null);

        assertEquals("QUALITY_BY_IMPACT", suggestion.getRuleCode());
        assertEquals(0, suggestion.getRefundAmount().compareTo(new BigDecimal("2.50")));
    }

    @Test
    void sub_scoped_row_is_hit_even_when_its_impact_is_any() {
        scoped("QUALITY_REWORK_ANY_IMPACT", "QUALITY", "UNUSABLE", "ANY",
                DamageLevel.MAJOR, RuleParty.ANY, Liability.SELLER, "0.35");
        DisputeCase dispute = structuredDispute(ReasonCode.QUALITY, SubReasonCode.UNUSABLE,
                ImpactScope.WHOLE_ORDER, "10.00");

        RuleSuggestion suggestion = suggestionService.suggest(dispute.getId(), DamageLevel.MAJOR, null);

        assertEquals("QUALITY_REWORK_ANY_IMPACT", suggestion.getRuleCode());
        assertEquals(0, suggestion.getRefundAmount().compareTo(new BigDecimal("3.50")));
    }

    @Test
    void new_dimension_falls_back_to_legacy_damage_rules() {
        // 事实组合在该事由下没有任何新维度行（子原因与影响范围都对不上），
        // 必须退回旧口径，而不是报「没有规则」把案子挡在门外
        DisputeCase dispute = structuredDispute(ReasonCode.QUALITY, SubReasonCode.UNUSABLE,
                ImpactScope.WHOLE_ORDER, "10.00");

        RuleSuggestion suggestion = suggestionService.suggest(dispute.getId(), DamageLevel.MAJOR, null);

        assertEquals("QUALITY_MAJOR", suggestion.getRuleCode(), "旧口径按 damage=MAJOR 命中");
        // 命中的是带具体子原因的旧行，回显的也是规则行自己的值
        assertEquals("NEEDS_REWORK", suggestion.getSubReasonCode());
        assertEquals(0, suggestion.getRefundAmount().compareTo(new BigDecimal("5.00")));
    }

    @Test
    void sub_reason_encodes_the_side_for_no_show() {
        // NO_SHOW 的两条规则 party 不同、子原因也不同；子原因本身就说明了是谁没到场，
        // 所以 role 传 ANY 也不会选错
        RuleMatch sellerNoShow = suggestionService.matchFor(ReasonCode.NO_SHOW,
                SubReasonCode.SELLER_NO_SHOW, ImpactScope.WHOLE_ORDER, DamageLevel.MODERATE, RuleParty.ANY);
        RuleMatch buyerNoShow = suggestionService.matchFor(ReasonCode.NO_SHOW,
                SubReasonCode.BUYER_NO_SHOW, ImpactScope.WHOLE_ORDER, DamageLevel.MODERATE, RuleParty.ANY);

        assertEquals("NO_SHOW_SELLER", sellerNoShow.ruleCode());
        assertEquals(0, sellerNoShow.ratio().compareTo(new BigDecimal("0.20")));
        assertEquals("NO_SHOW_BUYER", buyerNoShow.ruleCode());
        assertEquals(0, buyerNoShow.ratio().compareTo(new BigDecimal("0.80")));
    }

    @Test
    void unspecified_facts_reuse_the_old_three_arg_lookup() {
        // 旧案件（sub/impact 为空）传进新重载时必须等价于旧口径，不能悄悄改变结论
        RuleMatch viaNew = suggestionService.matchFor(ReasonCode.QUALITY, null, null,
                DamageLevel.MAJOR, RuleParty.ANY);
        RuleMatch viaOld = suggestionService.matchFor(ReasonCode.QUALITY, DamageLevel.MAJOR, RuleParty.ANY);

        assertEquals(viaOld.ruleCode(), viaNew.ruleCode());
        assertEquals(0, viaOld.ratio().compareTo(viaNew.ratio()));
    }

    /** Phase 2：带子原因与影响范围的一行规则 */
    private void scoped(String code, String reason, String sub, String impact, DamageLevel damage,
                        RuleParty role, Liability liability, String ratio) {
        RuleCatalog catalog = new RuleCatalog();
        catalog.setRuleCode(code);
        catalog.setReasonCode(reason);
        catalog.setSubReasonCode(sub);
        catalog.setImpactScope(impact);
        catalog.setDamageLevel(damage);
        catalog.setPartyRole(role);
        catalog.setDefaultLiability(liability);
        catalog.setDefaultRatio(new BigDecimal(ratio));
        catalog.setFactors("测试要素");
        catalog.setEnabled(true);
        ruleRepository.save(catalog);
    }

    /** 带结构化事实的案件：直接调 open，让服务端派生 damage */
    private DisputeCase structuredDispute(ReasonCode reason, SubReasonCode sub, ImpactScope impact, String price) {
        return disputeWith(new OpenDisputeReq(CaseType.APPEAL, reason, null, "规则建议测试",
                sub, impact, null), price);
    }

    private DisputeCase dispute(ReasonCode reason, DamageLevel damage, String price) {
        return disputeWith(new OpenDisputeReq(CaseType.APPEAL, reason, damage, "规则建议测试"), price);
    }

    private DisputeCase disputeWith(OpenDisputeReq request, String price) {
        User buyer = userService.register("rule_buyer_" + System.nanoTime(), "123456", "123456", "规则测试");
        User seller = userService.register("rule_seller_" + System.nanoTime(), "123456", "123456", "规则测试");
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        PublishReq publish = new PublishReq();
        publish.setTitle("规则建议用例");
        publish.setDescription("判责规则建议");
        publish.setPrice(new BigDecimal(price));
        publish.setCategory("跑腿");
        publish.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), publish);
        TradeOrder pending = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        TradeOrder order = orderService.accept(pending.getId(), seller.getId());
        return caseService.open(order.getId(), buyer.getId(), request);
    }
}
