package com.campus.bounty.dispute;

import com.campus.bounty.common.BizException;
import com.campus.bounty.dispute.dto.CaseView;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
import com.campus.bounty.support.DeliveryFixtures;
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
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
class JuryCourtTest {
    @Autowired JuryService juryService;
    @Autowired DisputeCaseService caseService;
    @Autowired VerdictService verdictService;
    @Autowired DisputeCaseRepository caseRepository;
    @Autowired JuryTaskRepository taskRepository;
    @Autowired VerdictRepository verdictRepository;
    @Autowired JurorStatRepository statRepository;
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired WalletService walletService;
    @Autowired UserService userService;
    @Autowired UserRepository userRepository;
    @Autowired JdbcTemplate jdbcTemplate;

    // AC-S4-07：计票达标即出裁决单，买方胜 = 全额退款
    @Test
    void jury_votes_buyer_and_generates_full_refund_verdict() {
        User buyer = register("jury_case_buyer");
        User seller = register("jury_case_seller");
        for (int i = 0; i < 5; i++) {
            createJuror("jury_case_juror_" + i);
        }
        TradeOrder order = inProgressOrder(buyer, seller, "小法庭全额退款");
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.NOT_DELIVERED, "一直没交付"));

        int drawn = juryService.assign(dispute.getId());
        assertTrue(drawn >= 3, "至少应抽出 3 名陪审员，实际 " + drawn);

        List<JuryTask> tasks = taskRepository.findByCaseIdOrderByIdAsc(dispute.getId());
        int required = tasks.size() / 2 + 1;
        for (int i = 0; i < required; i++) {
            juryService.vote(tasks.get(i).getId(), tasks.get(i).getJurorId(), PartyRole.BUYER, "证据充分");
        }

        DisputeCase settled = caseRepository.findById(dispute.getId()).orElseThrow();
        assertEquals(CaseStatus.VERDICT, settled.getStatus());

        Verdict verdict = verdictRepository.findByCaseIdOrderByIdDesc(dispute.getId()).get(0);
        assertEquals(VerdictStatus.APPROVED, verdict.getStatus());
        assertEquals(VerdictSource.JURY, verdict.getSource());
        assertEquals(Verdict.SYSTEM_REVIEWER, verdict.getReviewedBy());
        assertEquals(0, verdict.getRefundAmount().compareTo(new BigDecimal("5.00")));
        assertEquals(0, verdict.getReleaseAmount().signum());

        verdictService.execute(verdict.getId(), admin().getId());

        // 全额退款：买家的钱原样回来，卖家一分不拿
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getBalance()
                .compareTo(new BigDecimal("1000.00")));
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getFrozen().compareTo(BigDecimal.ZERO));
        assertEquals(0, walletService.getOrCreate(seller.getId()).getBalance().signum());
        assertEquals(OrderStatus.CANCELLED,
                orderRepository.findById(order.getId()).orElseThrow().getStatus());
    }

    @Test
    void vote_is_final_and_cannot_be_changed() {
        User buyer = register("jury_once_buyer");
        User seller = register("jury_once_seller");
        for (int i = 0; i < 5; i++) {
            createJuror("jury_once_juror_" + i);
        }
        TradeOrder order = inProgressOrder(buyer, seller, "不可改票");
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, "改票测试"));
        juryService.assign(dispute.getId());
        JuryTask task = taskRepository.findByCaseIdOrderByIdAsc(dispute.getId()).get(0);

        juryService.vote(task.getId(), task.getJurorId(), PartyRole.SELLER, "交付没问题");

        assertThrows(BizException.class, () ->
                juryService.vote(task.getId(), task.getJurorId(), PartyRole.BUYER, "我改主意了"));
    }

    // AC-S4-08：投票期间接口不下发任何计票
    @Test
    void vote_counts_are_hidden_while_voting() {
        User buyer = register("jury_blind_buyer");
        User seller = register("jury_blind_seller");
        for (int i = 0; i < 5; i++) {
            createJuror("jury_blind_juror_" + i);
        }
        TradeOrder order = inProgressOrder(buyer, seller, "盲投");
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.OTHER, "盲投测试"));
        juryService.assign(dispute.getId());
        List<JuryTask> tasks = taskRepository.findByCaseIdOrderByIdAsc(dispute.getId());
        juryService.vote(tasks.get(0).getId(), tasks.get(0).getJurorId(), PartyRole.BUYER, "先投一票");

        // 另一位陪审员看案件详情，看不到票数
        Long otherJuror = tasks.get(tasks.size() - 1).getJurorId();
        CaseView view = caseService.view(dispute.getId(), otherJuror);
        assertNull(view.getVoteSummary());
        assertFalse(view.getEvidences() == null);
        // 我的待审列表里也只有自己的任务，不含任何汇总
        assertTrue(juryService.myTasks(otherJuror).stream()
                .noneMatch(item -> item.getCaseId().equals(dispute.getId()) && item.isVoted()));
    }

    // AC-S4-12：与当事人有过交易的人不进候选池
    @Test
    void counterparty_of_party_is_excluded_from_pool() {
        User party = register("jury_exclude_party");
        User related = createJuror("jury_exclude_related");
        createJuror("jury_exclude_plain");
        // 制造一笔"当事人 <-> related"的历史交易
        jdbcTemplate.update("""
                insert into trade_order (post_id, buyer_id, seller_id, amount, status, created_at, updated_at)
                values (?, ?, ?, ?, 'COMPLETED', ?, ?)
                """, -1L, party.getId(), related.getId(), new BigDecimal("2.00"),
                LocalDateTime.now(), LocalDateTime.now());

        List<Long> drawn = statRepository.drawJurors(3, LocalDateTime.now(),
                List.of(party.getId(), related.getId()), PageRequest.of(0, 5));

        assertFalse(drawn.contains(related.getId()));
        assertFalse(drawn.contains(party.getId()));
    }

    // 金额超过小法庭上限的案件不能抽陪审团
    @Test
    void high_value_case_cannot_open_jury() {
        User buyer = register("jury_high_buyer");
        User seller = register("jury_high_seller");
        for (int i = 0; i < 5; i++) {
            createJuror("jury_high_juror_" + i);
        }
        TradeOrder order = inProgressOrder(buyer, seller, "超额案件", new BigDecimal("800.00"));
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, "金额较大"));

        assertEquals(CaseStage.L3, dispute.getStage());
        assertThrows(BizException.class, () -> juryService.assign(dispute.getId()));
    }

    // 投票到期：按已投多数流判，缺席者记一次 missed
    @Test
    void expired_voting_falls_back_to_cast_majority() {
        User buyer = register("jury_expire_buyer");
        User seller = register("jury_expire_seller");
        for (int i = 0; i < 5; i++) {
            createJuror("jury_expire_juror_" + i);
        }
        TradeOrder order = inProgressOrder(buyer, seller, "超时流判");
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.NOT_DELIVERED, "超时"));
        juryService.assign(dispute.getId());
        List<JuryTask> tasks = taskRepository.findByCaseIdOrderByIdAsc(dispute.getId());
        juryService.vote(tasks.get(0).getId(), tasks.get(0).getJurorId(), PartyRole.SELLER, "已交付");

        jdbcTemplate.update("update t_jury_task set expire_at = ? where case_id = ?",
                LocalDateTime.now().minusMinutes(1), dispute.getId());
        jdbcTemplate.update("update t_dispute_case set vote_deadline = ? where id = ?",
                LocalDateTime.now().minusMinutes(1), dispute.getId());

        juryService.sweepExpired(dispute.getId());

        assertEquals(CaseStatus.VERDICT,
                caseRepository.findById(dispute.getId()).orElseThrow().getStatus());
        Verdict verdict = verdictRepository.findByCaseIdOrderByIdDesc(dispute.getId()).get(0);
        assertEquals(0, verdict.getReleaseAmount().compareTo(new BigDecimal("5.00")));
        assertEquals(0, verdict.getRefundAmount().signum());
        // 未投的人记缺席
        Long absentee = tasks.get(tasks.size() - 1).getJurorId();
        assertTrue(statRepository.findByUserId(absentee).orElseThrow().getMissedCount() >= 1);
    }

    @Test
    void case_detail_hides_identity_from_juror() {
        User buyer = register("jury_anon_buyer");
        User seller = register("jury_anon_seller");
        for (int i = 0; i < 5; i++) {
            createJuror("jury_anon_juror_" + i);
        }
        TradeOrder order = inProgressOrder(buyer, seller, "脱敏视图");
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.MISMATCH, "脱敏测试"));
        juryService.assign(dispute.getId());
        Long juror = taskRepository.findByCaseIdOrderByIdAsc(dispute.getId()).get(0).getJurorId();

        CaseView view = caseService.view(dispute.getId(), juror);

        assertEquals("买家 A", view.getBuyerLabel());
        assertEquals("卖家 B", view.getSellerLabel());
        assertFalse(view.isParticipant());
        assertNull(view.getMyRole());
    }

    @Test
    void non_participant_cannot_view_case() {
        User buyer = register("jury_deny_buyer");
        User seller = register("jury_deny_seller");
        User outsider = register("jury_deny_outsider");
        TradeOrder order = inProgressOrder(buyer, seller, "越权查看");
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.OTHER, "越权测试"));

        assertThrows(BizException.class, () -> caseService.view(dispute.getId(), outsider.getId()));
    }

    private User createJuror(String username) {
        User juror = register(username);
        LocalDateTime now = LocalDateTime.now();
        for (int i = 0; i < 3; i++) {
            jdbcTemplate.update("""
                    insert into trade_order (post_id, buyer_id, seller_id, amount, status, created_at, updated_at)
                    values (?, ?, ?, ?, 'COMPLETED', ?, ?)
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

    @SuppressWarnings("unused")
    private TradeOrder deliver(TradeOrder order, User seller) {
        return orderService.deliver(order.getId(), seller.getId(), DeliveryFixtures.online());
    }
}
