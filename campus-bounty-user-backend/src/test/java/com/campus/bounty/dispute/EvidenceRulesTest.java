package com.campus.bounty.dispute;

import com.campus.bounty.common.BizException;
import com.campus.bounty.dispute.dto.EvidenceReq;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S5-03 举证规则：期限、轮次、逾期后果。
 *
 * <p>这一组规则的意义在于「不无限拉锯」：双方各两次机会、24 小时到点就结束，
 * 到期没答辩的记为放弃抗辩，到期还进不了小法庭的转管理员。任何一条缺失，
 * 纠纷就会永远停在 EVIDENCE 里等人来点。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class EvidenceRulesTest {
    @Autowired DisputeCaseService caseService;
    @Autowired DisputeCaseRepository caseRepository;
    @Autowired CaseEvidenceRepository evidenceRepository;
    @Autowired DisputeScheduler disputeScheduler;
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired WalletService walletService;
    @Autowired UserService userService;
    @Autowired JdbcTemplate jdbc;

    @Test
    void evidence_window_is_24_hours() {
        DisputeCase dispute = dispute("5.00", ReasonCode.QUALITY, DamageLevel.MAJOR);

        Duration window = Duration.between(LocalDateTime.now(), dispute.getRespondDeadline());
        assertTrue(window.toMinutes() >= 23 * 60 && window.toMinutes() <= 24 * 60 + 1,
                "举证期应为 24 小时，实际 " + window.toMinutes() + " 分钟");
    }

    @Test
    void same_party_can_submit_multiple_files_in_round_one() {
        DisputeCase dispute = dispute("5.00", ReasonCode.QUALITY, DamageLevel.MAJOR);
        Long buyerId = dispute.getAppellantId();

        caseService.submitEvidence(dispute.getId(), buyerId,
                new EvidenceReq(EvidenceType.STATEMENT, 1, "第一份说明", null));
        caseService.submitEvidence(dispute.getId(), buyerId,
                new EvidenceReq(EvidenceType.IMAGE, 1, null, "/uploads/a.png"));

        List<CaseEvidence> evidences = evidenceRepository.findByCaseIdOrderByIdAsc(dispute.getId());
        assertEquals(2, evidences.size(), "同一轮允许多条证据");
        assertTrue(evidences.stream().allMatch(e -> e.getRoundNo() == 1));
    }

    @Test
    void second_round_is_allowed_only_once() {
        DisputeCase dispute = dispute("5.00", ReasonCode.QUALITY, DamageLevel.MAJOR);
        Long buyerId = dispute.getAppellantId();

        caseService.submitEvidence(dispute.getId(), buyerId,
                new EvidenceReq(EvidenceType.STATEMENT, 2, "补充说明", null));

        assertThrows(BizException.class, () -> caseService.submitEvidence(dispute.getId(), buyerId,
                new EvidenceReq(EvidenceType.STATEMENT, 2, "再补一次", null)));
    }

    @Test
    void cannot_go_back_to_round_one_after_round_two() {
        DisputeCase dispute = dispute("5.00", ReasonCode.QUALITY, DamageLevel.MAJOR);
        Long buyerId = dispute.getAppellantId();

        caseService.submitEvidence(dispute.getId(), buyerId,
                new EvidenceReq(EvidenceType.STATEMENT, 2, "补充说明", null));

        assertThrows(BizException.class, () -> caseService.submitEvidence(dispute.getId(), buyerId,
                new EvidenceReq(EvidenceType.STATEMENT, 1, "倒回首发", null)));
    }

    @Test
    void round_number_must_be_one_or_two() {
        DisputeCase dispute = dispute("5.00", ReasonCode.QUALITY, DamageLevel.MAJOR);
        Long buyerId = dispute.getAppellantId();

        assertThrows(BizException.class, () -> caseService.submitEvidence(dispute.getId(), buyerId,
                new EvidenceReq(EvidenceType.STATEMENT, 3, "第三轮", null)));
    }

    /**
     * 双方首轮齐 ⟶ 48 小时仲裁窗口当场开始。
     *
     * <p>旧流程要等到举证截止才开审，材料当天就交齐也要白等一两天。
     * 现在只留「举证截止」作为不回应一方的兜底。
     */
    @Test
    void voting_starts_as_soon_as_both_first_rounds_are_in() {
        DisputeCase dispute = dispute("5.00", ReasonCode.QUALITY, DamageLevel.MAJOR);
        caseService.submitEvidence(dispute.getId(), dispute.getAppellantId(),
                new EvidenceReq(EvidenceType.STATEMENT, 1, "买家陈述", null));
        assertEquals(CaseStatus.EVIDENCE,
                caseRepository.findById(dispute.getId()).orElseThrow().getStatus(),
                "只有一方交，还没到开审的时候");

        caseService.submitEvidence(dispute.getId(), dispute.getRespondentId(),
                new EvidenceReq(EvidenceType.IMAGE, 1, null, "/uploads/seller.png"));

        DisputeCase opened = caseRepository.findById(dispute.getId()).orElseThrow();
        assertEquals(CaseStatus.VOTING, opened.getStatus(), "双方首轮齐应当立即开审");
        assertNotNull(opened.getVotingStartedAt(), "T0 要落库，轮次靠它算");
        assertTrue(opened.getVoteDeadline().isAfter(LocalDateTime.now().plusHours(47)),
                "仲裁窗口应为完整 48 小时，实际结束于 " + opened.getVoteDeadline());
    }

    @Test
    void supplement_is_accepted_during_voting_but_first_round_is_not() {
        DisputeCase dispute = dispute("5.00", ReasonCode.QUALITY, DamageLevel.MAJOR);
        caseService.submitEvidence(dispute.getId(), dispute.getAppellantId(),
                new EvidenceReq(EvidenceType.STATEMENT, 1, "买家陈述", null));
        caseService.submitEvidence(dispute.getId(), dispute.getRespondentId(),
                new EvidenceReq(EvidenceType.STATEMENT, 1, "卖家陈述", null));
        assertEquals(CaseStatus.VOTING,
                caseRepository.findById(dispute.getId()).orElseThrow().getStatus());

        // 开审后只剩补充一轮：首发收了，补充还能交，且每方一次
        caseService.submitEvidence(dispute.getId(), dispute.getAppellantId(),
                new EvidenceReq(EvidenceType.STATEMENT, 2, "补充说明", null));
        assertEquals(3, evidenceRepository.countByCaseId(dispute.getId()));
        assertThrows(BizException.class, () -> caseService.submitEvidence(dispute.getId(), dispute.getAppellantId(),
                new EvidenceReq(EvidenceType.STATEMENT, 2, "再补一次", null)));
        assertThrows(BizException.class, () -> caseService.submitEvidence(dispute.getId(), dispute.getRespondentId(),
                new EvidenceReq(EvidenceType.STATEMENT, 1, "开审后再补首发", null)));
    }

    @Test
    void late_respond_is_marked_when_respondent_has_no_evidence() {
        DisputeCase dispute = dispute("5.00", ReasonCode.QUALITY, DamageLevel.MAJOR);
        jdbc.update("update t_dispute_case set respond_deadline = ? where id = ?",
                LocalDateTime.now().minusMinutes(1), dispute.getId());

        disputeScheduler.sweep();

        assertTrue(caseRepository.findById(dispute.getId()).orElseThrow().isLateRespond());
    }

    @Test
    void respondent_who_submitted_evidence_is_not_marked_late() {
        DisputeCase dispute = dispute("5.00", ReasonCode.QUALITY, DamageLevel.MAJOR);
        caseService.submitEvidence(dispute.getId(), dispute.getRespondentId(),
                new EvidenceReq(EvidenceType.STATEMENT, 1, "我按时答辩了", null));
        jdbc.update("update t_dispute_case set respond_deadline = ? where id = ?",
                LocalDateTime.now().minusMinutes(1), dispute.getId());

        disputeScheduler.sweep();

        assertEquals(false, caseRepository.findById(dispute.getId()).orElseThrow().isLateRespond());
    }

    @Test
    void l3_case_escalates_at_deadline_instead_of_hanging() {
        DisputeCase dispute = dispute("600.00", ReasonCode.QUALITY, DamageLevel.MAJOR);
        assertEquals(CaseStage.L3, dispute.getStage(), "超过 500 元的纠纷不进小法庭");
        jdbc.update("update t_dispute_case set respond_deadline = ? where id = ?",
                LocalDateTime.now().minusMinutes(1), dispute.getId());

        disputeScheduler.sweep();

        DisputeCase reloaded = caseRepository.findById(dispute.getId()).orElseThrow();
        assertEquals(CaseStatus.ESCALATED, reloaded.getStatus(), "L3 到期必须转管理员，不能挂在举证中");
        assertTrue(reloaded.isLateRespond());
    }

    @Test
    void open_rejects_damage_level_without_rule() {
        User buyer = register("ev_rule_buyer");
        User seller = register("ev_rule_seller");
        TradeOrder order = inProgressOrder(buyer, seller, "无规则档位", "5.00");

        // LATE 只有 MINOR / MODERATE / MAJOR 三档，TOTAL 没有对应规则
        BizException error = assertThrows(BizException.class, () -> caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.LATE, DamageLevel.TOTAL, "迟延且完全没价值")));

        assertTrue(error.getMessage().contains("损害程度"), "应提示档位不受支持，实际：" + error.getMessage());
    }

    @Test
    void open_stores_declared_damage_level() {
        DisputeCase dispute = dispute("5.00", ReasonCode.QUALITY, DamageLevel.MINOR);

        assertEquals(DamageLevel.MINOR, caseRepository.findById(dispute.getId()).orElseThrow().getDamageLevel());
    }

    private DisputeCase dispute(String price, ReasonCode reason, DamageLevel damage) {
        User buyer = register("ev_buyer_" + System.nanoTime());
        User seller = register("ev_seller_" + System.nanoTime());
        TradeOrder order = inProgressOrder(buyer, seller, "举证规则用例", price);
        return caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, reason, damage, "举证规则测试"));
    }

    private TradeOrder inProgressOrder(User buyer, User seller, String title, String price) {
        walletService.recharge(buyer.getId(), new BigDecimal("2000.00"));
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("举证规则测试");
        request.setPrice(new BigDecimal(price));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder order = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        return orderService.accept(order.getId(), seller.getId());
    }

    private User register(String username) {
        return userService.register(username, "123456", "123456", "举证测试");
    }
}
