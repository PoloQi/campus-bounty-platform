package com.campus.bounty.dispute;

import com.campus.bounty.common.BizException;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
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
        rule("QUALITY_MAJOR", ReasonCode.QUALITY, DamageLevel.MAJOR, RuleParty.ANY, Liability.SELLER, "0.50", true);
        rule("QUALITY_ANY", ReasonCode.QUALITY, DamageLevel.ANY, RuleParty.ANY, Liability.SELLER, "0.10", true);
        rule("NO_SHOW_BUYER", ReasonCode.NO_SHOW, DamageLevel.MODERATE, RuleParty.BUYER, Liability.BUYER, "0.80", true);
        rule("NO_SHOW_SELLER", ReasonCode.NO_SHOW, DamageLevel.MODERATE, RuleParty.SELLER, Liability.SELLER, "0.20", true);
        rule("MISMATCH_ROUNDING", ReasonCode.MISMATCH, DamageLevel.ANY, RuleParty.ANY, Liability.SELLER, "0.30", true);
        rule("LATE_MODERATE", ReasonCode.LATE, DamageLevel.MODERATE, RuleParty.ANY, Liability.SELLER, "0.30", true);
        rule("LATE_DISABLED", ReasonCode.LATE, DamageLevel.MINOR, RuleParty.ANY, Liability.SELLER, "0.10", false);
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

        assertEquals("QUALITY_ANY", suggestion.getRuleCode());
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

    private void rule(String code, ReasonCode reason, DamageLevel damage, RuleParty role,
                      Liability liability, String ratio, boolean enabled) {
        RuleCatalog catalog = new RuleCatalog();
        catalog.setRuleCode(code);
        catalog.setReasonCode(reason.name());
        catalog.setDamageLevel(damage);
        catalog.setPartyRole(role);
        catalog.setDefaultLiability(liability);
        catalog.setDefaultRatio(new BigDecimal(ratio));
        catalog.setFactors("测试要素");
        catalog.setEnabled(enabled);
        ruleRepository.save(catalog);
    }

    private DisputeCase dispute(ReasonCode reason, DamageLevel damage, String price) {
        User buyer = userService.register("rule_buyer_" + reason + price, "123456", "123456", "规则测试");
        User seller = userService.register("rule_seller_" + reason + price, "123456", "123456", "规则测试");
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        PublishReq request = new PublishReq();
        request.setTitle("规则建议用例");
        request.setDescription("判责规则建议");
        request.setPrice(new BigDecimal(price));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder pending = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        TradeOrder order = orderService.accept(pending.getId(), seller.getId());
        return caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, reason, damage, "规则建议测试"));
    }
}
