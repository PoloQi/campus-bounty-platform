package com.campus.bounty.dispute;

import com.campus.bounty.common.BizException;
import com.campus.bounty.dispute.dto.CaseView;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.trade.TradeOrderService;
import com.campus.bounty.trade.TradePost;
import com.campus.bounty.trade.TradePostService;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * S5-04 裁决单从「给多少钱」升级为「按哪条规则、什么责任、什么比例」。
 *
 * <p>两个口径必须分开，混在一起就会互相打架：
 * <ul>
 *   <li>规则来源（ruleCode 非空）：以比例为锚，金额由比例推导，手填金额只能用来核对；</li>
 *   <li>手工裁决（ruleCode 为空）：以金额为锚，比例可空，填了就要自洽。</li>
 * </ul>
 * 无论哪条路，release + refund 必须恒等于订单金额——否则执行时钱包会凭空多出或少掉钱。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class VerdictFactsTest {
    @Autowired VerdictService verdictService;
    @Autowired DisputeCaseService caseService;
    @Autowired DisputeCaseRepository caseRepository;
    @Autowired RuleCatalogRepository ruleRepository;
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired WalletService walletService;
    @Autowired UserService userService;
    @Autowired UserRepository userRepository;

    @Test
    void verdict_records_liability_damage_and_ratio() {
        DisputeCase dispute = dispute("5.00");

        Verdict verdict = verdictService.create(dispute.getId(), VerdictSource.ADMIN,
                new BigDecimal("2.00"), new BigDecimal("3.00"), ReasonCode.LATE, "手工判定各担一部分",
                adminId(), new VerdictFacts(Liability.SELLER, DamageLevel.MODERATE,
                        null, null, new BigDecimal("0.60")));

        assertEquals(Liability.SELLER, verdict.getLiability());
        assertEquals(DamageLevel.MODERATE, verdict.getDamageLevel());
        assertEquals(0, verdict.getRatio().compareTo(new BigDecimal("0.60")));
        assertNull(verdict.getRuleCode(), "手工裁决不挂规则");
    }

    @Test
    void ratio_must_match_amount() {
        DisputeCase dispute = dispute("5.00");

        // 5.00 × 0.30 = 1.50，但手填退款 5.00：比例与金额说的是两件事，必须拒绝
        BizException error = assertThrows(BizException.class, () -> verdictService.create(
                dispute.getId(), VerdictSource.ADMIN,
                BigDecimal.ZERO, new BigDecimal("5.00"), ReasonCode.LATE, "比例与金额不一致",
                adminId(), new VerdictFacts(Liability.SELLER, DamageLevel.MODERATE,
                        null, null, new BigDecimal("0.30"))));

        assertEquals(true, error.getMessage().contains("比例"), "应指出比例与金额不一致，实际：" + error.getMessage());
    }

    @Test
    void rule_backed_verdict_uses_rule_ratio_and_version() {
        DisputeCase dispute = dispute("5.00");
        RuleCatalog rule = ruleRepository.findByRuleCode("LATE_MODERATE").orElseThrow();

        // 规则来源：手填的金额必须与 5.00 × 0.30 = 1.50 一致
        Verdict verdict = verdictService.create(dispute.getId(), VerdictSource.ADMIN,
                new BigDecimal("3.50"), new BigDecimal("1.50"), ReasonCode.LATE, "按规则：迟延 1-6 小时",
                adminId(), new VerdictFacts(Liability.SELLER, DamageLevel.MODERATE,
                        "LATE_MODERATE", 99, new BigDecimal("0.30")));

        assertEquals("LATE_MODERATE", verdict.getRuleCode());
        assertEquals(Integer.valueOf(rule.getVersion()), verdict.getRuleVersion(), "版本以库里为准，不采信前端传来的值");
        assertEquals(0, verdict.getRatio().compareTo(new BigDecimal("0.30")));

        DisputeCase reloaded = caseRepository.findById(dispute.getId()).orElseThrow();
        assertEquals(Liability.SELLER, reloaded.getLiability());
        assertEquals("LATE_MODERATE", reloaded.getRuleCode());
        assertEquals(Integer.valueOf(rule.getVersion()), reloaded.getRuleVersion());
    }

    @Test
    void rule_backed_verdict_rejects_mismatched_liability() {
        DisputeCase dispute = dispute("5.00");

        assertThrows(BizException.class, () -> verdictService.create(dispute.getId(), VerdictSource.ADMIN,
                new BigDecimal("3.50"), new BigDecimal("1.50"), ReasonCode.LATE, "责任与规则不符",
                adminId(), new VerdictFacts(Liability.BUYER, DamageLevel.MODERATE,
                        "LATE_MODERATE", 1, new BigDecimal("0.30"))));
    }

    @Test
    void disabled_rule_cannot_back_a_verdict() {
        DisputeCase dispute = dispute("5.00");
        RuleCatalog rule = ruleRepository.findByRuleCode("LATE_MODERATE").orElseThrow();
        rule.setEnabled(false);
        ruleRepository.save(rule);

        assertThrows(BizException.class, () -> verdictService.create(dispute.getId(), VerdictSource.ADMIN,
                new BigDecimal("3.50"), new BigDecimal("1.50"), ReasonCode.LATE, "停用规则不能用",
                adminId(), new VerdictFacts(Liability.SELLER, DamageLevel.MODERATE,
                        "LATE_MODERATE", 1, new BigDecimal("0.30"))));
    }

    @Test
    void liability_and_damage_are_required_when_facts_are_given() {
        DisputeCase dispute = dispute("5.00");

        assertThrows(BizException.class, () -> verdictService.create(dispute.getId(), VerdictSource.ADMIN,
                new BigDecimal("2.00"), new BigDecimal("3.00"), ReasonCode.LATE, "缺责任归属",
                adminId(), new VerdictFacts(null, DamageLevel.MODERATE, null, null, null)));

        assertThrows(BizException.class, () -> verdictService.create(dispute.getId(), VerdictSource.ADMIN,
                new BigDecimal("2.00"), new BigDecimal("3.00"), ReasonCode.LATE, "缺损害程度",
                adminId(), new VerdictFacts(Liability.SELLER, null, null, null, null)));
    }

    @Test
    void case_view_exposes_liability_facts_after_verdict() {
        DisputeCase dispute = dispute("5.00");
        verdictService.create(dispute.getId(), VerdictSource.ADMIN,
                new BigDecimal("3.50"), new BigDecimal("1.50"), ReasonCode.LATE, "迟延 1-6 小时，退 30%",
                adminId(), new VerdictFacts(Liability.SELLER, DamageLevel.MODERATE,
                        "LATE_MODERATE", 1, new BigDecimal("0.30")));

        CaseView view = caseService.view(dispute.getId(), adminId());

        assertEquals(Liability.SELLER, view.getLiability());
        assertEquals(DamageLevel.MODERATE, view.getDamageLevel());
        assertEquals("LATE_MODERATE", view.getRuleCode());
        assertEquals(Integer.valueOf(1), view.getRuleVersion());
        assertEquals(false, view.isLateRespond());
        assertEquals(true, view.getLiabilityNote() != null && !view.getLiabilityNote().isBlank(),
                "判责理由要能进案件时间线");
        assertEquals(true, view.getServerNow() != null, "前端倒计时要靠服务端时间校准");
    }

    private DisputeCase dispute(String price) {
        User buyer = userService.register("vf_buyer_" + price + System.nanoTime(), "123456", "123456", "判责事实");
        User seller = userService.register("vf_seller_" + price + System.nanoTime(), "123456", "123456", "判责事实");
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        PublishReq request = new PublishReq();
        request.setTitle("判责事实用例");
        request.setDescription("裁决落判责字段");
        request.setPrice(new BigDecimal(price));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder pending = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        TradeOrder order = orderService.accept(pending.getId(), seller.getId());
        return caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.LATE, DamageLevel.MODERATE, "迟延交付"));
    }

    private Long adminId() {
        return userRepository.findByUsername("admin").orElseThrow().getId();
    }
}
