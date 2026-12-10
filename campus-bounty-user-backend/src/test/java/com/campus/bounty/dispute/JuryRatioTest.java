package com.campus.bounty.dispute;

import com.campus.bounty.dispute.dto.EvidenceReq;
import com.campus.bounty.dispute.dto.JuryVoteResult;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * S5-02 小法庭只定责任，金额按规则比例。
 *
 * <p>为什么不让陪审员直接定金额：同一组事实换五个人判，比例就会漂。让规则库给刻度、
 * 陪审员只回答「谁担责」，结论才能复现，也才解释得清。
 *
 * <p>缺规则时不能把第三票吞掉：票已落库、奖励已发，转管理员是唯一的正确出口。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class JuryRatioTest {
    @Autowired JuryService juryService;
    @Autowired DisputeCaseService caseService;
    @Autowired DisputeCaseRepository caseRepository;
    @Autowired VerdictRepository verdictRepository;
    @Autowired RuleCatalogRepository ruleRepository;
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired WalletService walletService;
    @Autowired UserService userService;
    @Autowired UserRepository userRepository;
    @Autowired JdbcTemplate jdbcTemplate;

    @BeforeEach
    void seedRules() {
        RuleFixtures.seedJuryRules(ruleRepository);
    }

    @Test
    void buyer_wins_and_seller_pays_rule_ratio() {
        CaseContext context = openCase(ReasonCode.QUALITY, DamageLevel.MAJOR, "10.00");

        Verdict verdict = threeVotes(context, PartyRole.BUYER);

        // QUALITY + MAJOR + 卖家担责 → 50%，订单 10 元
        assertEquals(0, verdict.getRefundAmount().compareTo(new BigDecimal("5.00")));
        assertEquals(0, verdict.getReleaseAmount().compareTo(new BigDecimal("5.00")));
        assertEquals("QUALITY_MAJOR", verdict.getRuleCode());
        assertEquals(Liability.SELLER, verdict.getLiability());
        assertEquals(0, verdict.getRatio().compareTo(new BigDecimal("0.50")));
    }

    @Test
    void seller_wins_and_buyer_bears_rule_ratio() {
        CaseContext context = openCase(ReasonCode.NO_SHOW, DamageLevel.MODERATE, "10.00");

        Verdict verdict = threeVotes(context, PartyRole.SELLER);

        // NO_SHOW 的买方版本：买家违约退 80%，20% 作卖家时间成本
        assertEquals(0, verdict.getRefundAmount().compareTo(new BigDecimal("8.00")));
        assertEquals(0, verdict.getReleaseAmount().compareTo(new BigDecimal("2.00")));
        assertEquals("NO_SHOW_BUYER", verdict.getRuleCode());
        assertEquals(Liability.BUYER, verdict.getLiability());
    }

    @Test
    void sub_reason_and_impact_decide_the_ratio() {
        // 一条只属于「完全不可用」的口径：陪审只定谁担责，比例来自事实组合
        RuleFixtures.seed(ruleRepository, "QUALITY_UNUSABLE_90", "QUALITY", "UNUSABLE", "WHOLE_ORDER",
                DamageLevel.TOTAL, RuleParty.ANY, Liability.SELLER, "0.90");
        CaseContext context = openStructuredCase(ReasonCode.QUALITY, SubReasonCode.UNUSABLE,
                ImpactScope.WHOLE_ORDER, "10.00");

        Verdict verdict = threeVotes(context, PartyRole.BUYER);

        assertEquals("QUALITY_UNUSABLE_90", verdict.getRuleCode());
        assertEquals(0, verdict.getRatio().compareTo(new BigDecimal("0.90")));
        assertEquals(0, verdict.getRefundAmount().compareTo(new BigDecimal("9.00")));
        assertEquals(0, verdict.getReleaseAmount().compareTo(new BigDecimal("1.00")));
    }

    @Test
    void legacy_case_without_facts_still_uses_the_old_damage_lookup() {
        // 旧案件 sub/impact 为空：新维度直接退到旧口径，不能因为规则行改成四元组就查不到
        CaseContext context = openCase(ReasonCode.LATE, DamageLevel.MODERATE, "10.00");

        Verdict verdict = threeVotes(context, PartyRole.BUYER);

        assertEquals("LATE_MODERATE", verdict.getRuleCode());
        assertEquals(0, verdict.getRefundAmount().compareTo(new BigDecimal("3.00")));
    }

    @Test
    void missing_rule_escalates_without_rolling_back_vote() {
        CaseContext context = openCase(ReasonCode.QUALITY, DamageLevel.MAJOR, "10.00");
        juryService.openVoting(context.disputeId());
        List<User> jurors = context.jurors();
        juryService.vote(context.disputeId(), jurors.get(0).getId(), PartyRole.BUYER, "第一票");
        juryService.vote(context.disputeId(), jurors.get(1).getId(), PartyRole.BUYER, "第二票");

        // 第三票落下之前规则库被清空：这一票必须照常保存，只是案子转管理员
        ruleRepository.deleteAll();
        ruleRepository.flush();
        JuryVoteResult result = juryService.vote(context.disputeId(), jurors.get(2).getId(),
                PartyRole.BUYER, "第三票");

        DisputeCase reloaded = caseRepository.findById(context.disputeId()).orElseThrow();
        assertEquals(CaseStatus.ESCALATED, reloaded.getStatus());
        assertNull(reloaded.getVerdictId(), "缺规则不能凭猜出单");
        assertEquals("GRANTED", result.getRewardStatus(), "投票人不能因为案子判不了就被扣奖励");
    }

    private Verdict threeVotes(CaseContext context, PartyRole vote) {
        juryService.openVoting(context.disputeId());
        for (User juror : context.jurors()) {
            juryService.vote(context.disputeId(), juror.getId(), vote, "小法庭裁决理由");
        }
        DisputeCase settled = caseRepository.findById(context.disputeId()).orElseThrow();
        assertEquals(CaseStatus.VERDICT, settled.getStatus());
        return verdictRepository.findById(settled.getVerdictId()).orElseThrow();
    }

    private CaseContext openCase(ReasonCode reason, DamageLevel damage, String price) {
        return openCase(new OpenDisputeReq(CaseType.APPEAL, reason, damage, "小法庭比例测试"), price);
    }

    private CaseContext openStructuredCase(ReasonCode reason, SubReasonCode sub,
                                           ImpactScope impact, String price) {
        return openCase(new OpenDisputeReq(CaseType.APPEAL, reason, null, "小法庭比例测试",
                sub, impact, null), price);
    }

    private CaseContext openCase(OpenDisputeReq request, String price) {
        User buyer = register("ratio_buyer_" + System.nanoTime());
        User seller = register("ratio_seller_" + System.nanoTime());
        walletService.recharge(buyer.getId(), new BigDecimal("1000.00"));
        PublishReq publish = new PublishReq();
        publish.setTitle("小法庭比例用例");
        publish.setDescription("责任与比例");
        publish.setPrice(new BigDecimal(price));
        publish.setCategory("跑腿");
        publish.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), publish);
        TradeOrder pending = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        TradeOrder order = orderService.accept(pending.getId(), seller.getId());
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(), request);
        caseService.submitEvidence(dispute.getId(), buyer.getId(),
                new EvidenceReq(EvidenceType.STATEMENT, "买家陈述", null));
        return new CaseContext(dispute.getId(), List.of(
                createJuror("ratio_juror_a_" + System.nanoTime()),
                createJuror("ratio_juror_b_" + System.nanoTime()),
                createJuror("ratio_juror_c_" + System.nanoTime())));
    }

    private User createJuror(String username) {
        User juror = register(username);
        LocalDateTime now = LocalDateTime.now();
        for (int i = 0; i < 3; i++) {
            jdbcTemplate.update("""
                    insert into trade_order (post_id, buyer_id, seller_id, amount, status, cancel_penalty, refunded_amount, created_at, updated_at)
                    values (?, ?, ?, ?, 'COMPLETED', 0.00, 0.00, ?, ?)
                    """, -1L, juror.getId(), admin().getId(), new BigDecimal("1.00"), now, now);
        }
        return juror;
    }

    private User admin() {
        return userRepository.findByUsername("admin").orElseThrow();
    }

    private User register(String username) {
        return userService.register(username, "123456", "123456", "比例测试");
    }

    private record CaseContext(Long disputeId, List<User> jurors) {
    }
}
