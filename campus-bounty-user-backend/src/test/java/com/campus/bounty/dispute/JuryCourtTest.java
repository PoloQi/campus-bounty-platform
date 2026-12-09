package com.campus.bounty.dispute;

import com.campus.bounty.common.BizException;
import com.campus.bounty.dispute.dto.EvidenceReq;
import com.campus.bounty.dispute.dto.JuryCaseView;
import com.campus.bounty.dispute.dto.JuryPublicCaseView;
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
import com.campus.bounty.wallet.WalletAccount;
import com.campus.bounty.wallet.WalletLogRepository;
import com.campus.bounty.wallet.WalletService;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class JuryCourtTest {
    @Autowired JuryService juryService;
    @Autowired DisputeCaseService caseService;
    @Autowired VerdictService verdictService;
    @Autowired DisputeCaseRepository caseRepository;
    @Autowired JuryTaskRepository taskRepository;
    @Autowired VerdictRepository verdictRepository;
    @Autowired JurorStatRepository statRepository;
    @Autowired CaseEvidenceRepository evidenceRepository;
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired WalletService walletService;
    @Autowired WalletLogRepository walletLogRepository;
    @Autowired UserService userService;
    @Autowired UserRepository userRepository;
    @Autowired JdbcTemplate jdbcTemplate;
    @PersistenceContext EntityManager entityManager;
    private final ObjectMapper objectMapper = new ObjectMapper()
            .disable(MapperFeature.REQUIRE_HANDLERS_FOR_JAVA8_TIMES);

    @Test
    void open_voting_does_not_assign_random_tasks() {
        User buyer = register("jury_open_buyer");
        User seller = register("jury_open_seller");
        DisputeCase dispute = dispute(inProgressOrder(buyer, seller, "自愿评审"), buyer);

        juryService.openVoting(dispute.getId());

        DisputeCase opened = caseRepository.findById(dispute.getId()).orElseThrow();
        assertEquals(CaseStatus.VOTING, opened.getStatus());
        assertTrue(opened.getVoteDeadline().isAfter(LocalDateTime.now().plusHours(23)));
        assertEquals(0, taskRepository.countByCaseId(dispute.getId()));
    }

    @Test
    void three_buyer_votes_generate_verdict_and_immediate_publication() throws Exception {
        User buyer = register("jury_case_buyer");
        User seller = register("jury_case_seller");
        List<User> jurors = List.of(createJuror("jury_case_juror_1"),
                createJuror("jury_case_juror_2"), createJuror("jury_case_juror_3"));
        TradeOrder order = inProgressOrder(buyer, seller, "小法庭全额退款");
        DisputeCase dispute = dispute(order, buyer);
        caseService.submitEvidence(dispute.getId(), buyer.getId(),
                new EvidenceReq(EvidenceType.STATEMENT, "买家陈述", null));
        caseService.submitEvidence(dispute.getId(), seller.getId(),
                new EvidenceReq(EvidenceType.IMAGE, null, "/uploads/evidence.png"));
        juryService.openVoting(dispute.getId());

        juryService.vote(dispute.getId(), jurors.get(0).getId(), PartyRole.BUYER, "第一份评审理由");
        juryService.vote(dispute.getId(), jurors.get(1).getId(), PartyRole.BUYER, "第二份评审理由");
        assertEquals(CaseStatus.VOTING, caseRepository.findById(dispute.getId()).orElseThrow().getStatus());
        juryService.vote(dispute.getId(), jurors.get(2).getId(), PartyRole.BUYER, "第三份评审理由");

        DisputeCase settled = caseRepository.findById(dispute.getId()).orElseThrow();
        assertEquals(CaseStatus.VERDICT, settled.getStatus());
        Verdict verdict = verdictRepository.findById(settled.getVerdictId()).orElseThrow();
        assertEquals(VerdictStatus.APPROVED, verdict.getStatus());
        // S5 起小法庭只定责任，金额按规则比例：QUALITY + MAJOR → 退 50%
        assertEquals("QUALITY_MAJOR", verdict.getRuleCode());
        assertEquals(0, verdict.getRefundAmount().compareTo(new BigDecimal("2.50")));

        JuryPublicCaseView publication = juryService.publicCase(dispute.getId());
        assertEquals(2, publication.getEvidences().size());
        assertEquals(3, publication.getReviews().size());
        assertEquals("评审员 1", publication.getReviews().get(0).getReviewerLabel());
        assertEquals("第三份评审理由", publication.getReviews().get(2).getReason());
        assertEquals(verdict.getCreatedAt().plusDays(3), publication.getPublicUntil());
        String json = objectMapper.writeValueAsString(publication);
        assertFalse(json.contains("orderId"));
        assertFalse(json.contains("jurorId"));
        assertFalse(json.contains("uploaderId"));
        assertFalse(json.contains("appellantId"));

        verdictService.execute(verdict.getId(), admin().getId());
        assertEquals(verdict.getCreatedAt().plusDays(3),
                juryService.publicCase(dispute.getId()).getPublicUntil(), "执行划账不能重置公示期");
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getBalance()
                .compareTo(new BigDecimal("997.50")));
        // 部分退款意味着卖家仍然交付了部分价值，订单算成交（COMPLETED），不是整单取消
        assertEquals(OrderStatus.COMPLETED,
                orderRepository.findById(order.getId()).orElseThrow().getStatus());
    }

    @Test
    void vote_is_final_and_same_retry_is_idempotent() {
        User buyer = register("jury_once_buyer");
        User seller = register("jury_once_seller");
        User juror = createJuror("jury_once_juror");
        DisputeCase dispute = dispute(inProgressOrder(buyer, seller, "不可改票"), buyer);
        juryService.openVoting(dispute.getId());

        JuryVoteResult first = juryService.vote(dispute.getId(), juror.getId(), PartyRole.SELLER, "交付没问题");
        JuryVoteResult retry = juryService.vote(dispute.getId(), juror.getId(), PartyRole.SELLER, "交付没问题");

        assertEquals(first.getTaskId(), retry.getTaskId());
        assertEquals(1, taskRepository.countByCaseId(dispute.getId()));
        assertThrows(BizException.class, () ->
                juryService.vote(dispute.getId(), juror.getId(), PartyRole.BUYER, "我改主意了"));
    }

    @Test
    void blank_reason_is_rejected_and_long_reason_is_preserved() {
        User buyer = register("jury_reason_buyer");
        User seller = register("jury_reason_seller");
        User juror = createJuror("jury_reason_juror");
        DisputeCase dispute = dispute(inProgressOrder(buyer, seller, "评审理由"), buyer);
        juryService.openVoting(dispute.getId());

        assertThrows(BizException.class, () ->
                juryService.vote(dispute.getId(), juror.getId(), PartyRole.BUYER, "  "));
        String longReason = "事实与证据".repeat(100);
        juryService.vote(dispute.getId(), juror.getId(), PartyRole.BUYER, longReason);

        JuryTask task = taskRepository.findByCaseIdAndJurorId(dispute.getId(), juror.getId()).orElseThrow();
        assertEquals(longReason, task.getReason());
    }

    @Test
    void voting_view_hides_counts_and_other_juror_reasons() throws Exception {
        User buyer = register("jury_blind_buyer");
        User seller = register("jury_blind_seller");
        User first = createJuror("jury_blind_juror_1");
        User other = createJuror("jury_blind_juror_2");
        DisputeCase dispute = dispute(inProgressOrder(buyer, seller, "盲投"), buyer);
        juryService.openVoting(dispute.getId());
        juryService.vote(dispute.getId(), first.getId(), PartyRole.BUYER, "不应提前公开的理由");

        JuryCaseView view = juryService.juryCase(dispute.getId(), other.getId());
        assertNull(view.getMyVote());
        assertNotNull(view.getEvidences());
        String json = objectMapper.writeValueAsString(view);
        assertFalse(json.contains("buyerVotes"));
        assertFalse(json.contains("juryReasons"));
        assertFalse(json.contains("不应提前公开的理由"));
    }

    /**
     * 大厅对所有人可见，回避只决定「能不能投」。
     *
     * <p>这条在 S9 改了口径：旧实现把与当事人有过交易的旁观者整个从列表里抹掉，
     * 结果当事人自己都常常找不到案子。脱敏事实本来就是公开的，
     * 藏起案件既挡不住谁，又让「看得见但投不了」这件事变得无法解释。
     */
    @Test
    void related_user_sees_case_in_hall_but_cannot_vote() {
        User buyer = register("jury_exclude_buyer");
        User seller = register("jury_exclude_seller");
        User related = createJuror("jury_exclude_related");
        User plain = createJuror("jury_exclude_plain");
        LocalDateTime now = LocalDateTime.now();
        jdbcTemplate.update("""
                insert into trade_order (post_id, buyer_id, seller_id, amount, status, cancel_penalty, refunded_amount, created_at, updated_at)
                values (?, ?, ?, ?, 'COMPLETED', 0.00, 0.00, ?, ?)
                """, -1L, buyer.getId(), related.getId(), new BigDecimal("2.00"), now, now);
        DisputeCase dispute = dispute(inProgressOrder(buyer, seller, "回避"), buyer);
        juryService.openVoting(dispute.getId());

        assertTrue(juryService.openCases(plain.getId()).stream()
                .anyMatch(item -> item.getCaseId().equals(dispute.getId())));

        JuryCaseView relatedCase = juryService.openCases(related.getId()).stream()
                .filter(item -> item.getCaseId().equals(dispute.getId()))
                .findFirst().orElseThrow();
        assertFalse(relatedCase.isCanVote(), "有关系的人不能投票");
        assertTrue(relatedCase.getVoteBlockReason().contains("回避"), relatedCase.getVoteBlockReason());

        // 读事实可以，投票必须拦住——真正生效的是 vote() 里的同一套判定
        assertFalse(juryService.juryCase(dispute.getId(), related.getId()).isCanVote());
        assertThrows(BizException.class,
                () -> juryService.vote(dispute.getId(), related.getId(), PartyRole.BUYER, "我有关系也要投"));
    }

    @Test
    void high_value_case_cannot_open_jury() {
        User buyer = register("jury_high_buyer");
        User seller = register("jury_high_seller");
        TradeOrder order = inProgressOrder(buyer, seller, "超额案件", new BigDecimal("800.00"));
        DisputeCase dispute = dispute(order, buyer);

        assertEquals(CaseStage.L3, dispute.getStage());
        assertThrows(BizException.class, () -> juryService.openVoting(dispute.getId()));
    }

    @Test
    void expired_voting_without_three_votes_escalates_even_with_cast_majority() {
        User buyer = register("jury_expire_buyer");
        User seller = register("jury_expire_seller");
        User first = createJuror("jury_expire_juror_1");
        User second = createJuror("jury_expire_juror_2");
        DisputeCase dispute = dispute(inProgressOrder(buyer, seller, "超时流判"), buyer);
        juryService.openVoting(dispute.getId());
        juryService.vote(dispute.getId(), first.getId(), PartyRole.SELLER, "已交付");
        juryService.vote(dispute.getId(), second.getId(), PartyRole.SELLER, "有交付凭证");
        jdbcTemplate.update("update t_dispute_case set vote_deadline = ? where id = ?",
                LocalDateTime.now().minusMinutes(1), dispute.getId());
        entityManager.clear();

        juryService.sweepExpired(dispute.getId());

        DisputeCase expired = caseRepository.findById(dispute.getId()).orElseThrow();
        assertEquals(CaseStatus.ESCALATED, expired.getStatus());
        assertEquals(CaseStage.L3, expired.getStage());
        assertTrue(verdictRepository.findByCaseIdOrderByIdDesc(dispute.getId()).isEmpty());
        assertEquals(0, statRepository.findByUserId(first.getId()).orElseThrow().getMissedCount());
    }

    @Test
    void valid_vote_rewards_fifty_cents_and_daily_cap_does_not_block_voting() {
        User buyer = register("jury_reward_buyer");
        User seller = register("jury_reward_seller");
        User juror = createJuror("jury_reward_juror");

        for (int i = 0; i < 5; i++) {
            DisputeCase dispute = dispute(inProgressOrder(buyer, seller, "奖励 " + i), buyer);
            juryService.openVoting(dispute.getId());
            JuryVoteResult result = juryService.vote(dispute.getId(), juror.getId(), PartyRole.BUYER, "理由 " + i);
            if (i < 4) {
                assertEquals("GRANTED", result.getRewardStatus());
                assertEquals(0, result.getRewardAmount().compareTo(new BigDecimal("0.50")));
            } else {
                assertEquals("DAILY_CAPPED", result.getRewardStatus());
                assertEquals(0, result.getRewardAmount().signum());
            }
        }

        assertEquals(0, walletService.getOrCreate(juror.getId()).getBalance().compareTo(new BigDecimal("2.00")));
        assertEquals(0, walletLogRepository.totalByAccount(juror.getId(), WalletAccount.AVAILABLE)
                .compareTo(new BigDecimal("2.00")));
        assertEquals(4, walletService.logs(juror.getId()).stream().filter(log -> "JURY_REWARD".equals(log.getType())).count());
    }

    @Test
    void public_case_expires_three_days_after_verdict_creation() {
        User buyer = register("jury_public_buyer");
        User seller = register("jury_public_seller");
        List<User> jurors = List.of(createJuror("jury_public_juror_1"),
                createJuror("jury_public_juror_2"), createJuror("jury_public_juror_3"));
        DisputeCase dispute = dispute(inProgressOrder(buyer, seller, "公示期限"), buyer);
        juryService.openVoting(dispute.getId());
        for (User juror : jurors) {
            juryService.vote(dispute.getId(), juror.getId(), PartyRole.BUYER, "证据充分");
        }
        Verdict verdict = verdictRepository.findById(caseRepository.findById(dispute.getId()).orElseThrow().getVerdictId())
                .orElseThrow();
        jdbcTemplate.update("update t_verdict set created_at = ? where id = ?",
                LocalDateTime.now().minusDays(4), verdict.getId());
        entityManager.clear();

        assertTrue(juryService.publicCases().stream().noneMatch(item -> item.getCaseId().equals(dispute.getId())));
        assertThrows(BizException.class, () -> juryService.publicCase(dispute.getId()));
    }

    @Test
    void qualified_user_cannot_preview_evidence_before_voting_opens() {
        User buyer = register("jury_preview_buyer");
        User seller = register("jury_preview_seller");
        User juror = createJuror("jury_preview_juror");
        DisputeCase dispute = dispute(inProgressOrder(buyer, seller, "举证期权限"), buyer);

        assertThrows(BizException.class, () -> juryService.juryCase(dispute.getId(), juror.getId()));
    }

    @Test
    void non_participant_still_cannot_use_private_case_view() {
        User buyer = register("jury_deny_buyer");
        User seller = register("jury_deny_seller");
        User outsider = register("jury_deny_outsider");
        DisputeCase dispute = dispute(inProgressOrder(buyer, seller, "越权查看"), buyer);

        assertThrows(BizException.class, () -> caseService.view(dispute.getId(), outsider.getId()));
    }

    private DisputeCase dispute(TradeOrder order, User buyer) {
        return caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "交付内容与约定不符"));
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

    private TradeOrder inProgressOrder(User buyer, User seller, String title) {
        return inProgressOrder(buyer, seller, title, new BigDecimal("5.00"));
    }

    private TradeOrder inProgressOrder(User buyer, User seller, String title, BigDecimal price) {
        walletService.recharge(buyer.getId(), new BigDecimal("1000.00"));
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("小法庭测试");
        request.setPrice(price);
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder order = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        return orderService.accept(order.getId(), seller.getId());
    }

    private User register(String username) {
        return userService.register(username, "123456", "123456", "小法庭测试");
    }
}
