package com.campus.bounty.dispute;

import com.campus.bounty.common.BizException;
import com.campus.bounty.dispute.dto.EvidenceReq;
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
import com.campus.bounty.wallet.WalletAccount;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
class DisputeFlowTest {
    @Autowired DisputeCaseService caseService;
    @Autowired VerdictService verdictService;
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired WalletService walletService;
    @Autowired UserService userService;
    @Autowired UserRepository userRepository;
    @Autowired DisputeCaseRepository caseRepository;
    @Autowired CaseEvidenceRepository evidenceRepository;
    @Autowired VerdictRepository verdictRepository;
    @Autowired JdbcTemplate jdbcTemplate;

    @Test
    void dispute_opens_and_blocks_normal_flows() {
        User buyer = register("dispute_block_buyer");
        User seller = register("dispute_block_seller");
        TradeOrder order = inProgressOrder(buyer, seller, "争议挂起");

        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.NOT_DELIVERED, DamageLevel.TOTAL, "一直没交付"));

        assertEquals(CaseStatus.EVIDENCE, dispute.getStatus());
        assertEquals(CaseStage.L2, dispute.getStage());
        assertEquals(PartyRole.BUYER, dispute.getAppellantRole());
        assertEquals(seller.getId(), dispute.getRespondentId());
        assertEquals(OrderStatus.DISPUTED, orderRepository.findById(order.getId()).orElseThrow().getStatus());

        assertThrows(BizException.class, () -> orderService.deliver(order.getId(), seller.getId(),
                DeliveryFixtures.online()));
        assertThrows(BizException.class, () -> orderService.confirm(order.getId(), buyer.getId()));
        assertThrows(BizException.class, () -> orderService.cancel(order.getId(), buyer.getId()));
    }

    @Test
    void only_parties_can_submit_evidence() {
        User buyer = register("dispute_ev_buyer");
        User seller = register("dispute_ev_seller");
        User other = register("dispute_ev_other");
        TradeOrder order = inProgressOrder(buyer, seller, "证据权限");
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.MISMATCH, DamageLevel.MINOR, "内容不符"));

        assertThrows(BizException.class, () -> caseService.submitEvidence(dispute.getId(), other.getId(),
                new EvidenceReq(EvidenceType.STATEMENT, "我来说两句", null)));

        caseService.submitEvidence(dispute.getId(), buyer.getId(),
                new EvidenceReq(EvidenceType.STATEMENT, "约定的内容是这样", null));
        caseService.submitEvidence(dispute.getId(), seller.getId(),
                new EvidenceReq(EvidenceType.IMAGE, "交付截图", "https://img.example.com/s.png"));

        assertEquals(2, evidenceRepository.countByCaseId(dispute.getId()));
    }

    @Test
    void evidence_text_requires_content() {
        User buyer = register("dispute_blank_buyer");
        User seller = register("dispute_blank_seller");
        TradeOrder order = inProgressOrder(buyer, seller, "空证据");
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "质量不行"));

        assertThrows(BizException.class, () -> caseService.submitEvidence(dispute.getId(), buyer.getId(),
                new EvidenceReq(EvidenceType.STATEMENT, "   ", null)));
        assertThrows(BizException.class, () -> caseService.submitEvidence(dispute.getId(), buyer.getId(),
                new EvidenceReq(EvidenceType.IMAGE, "截图", null)));
    }

    // AC-S4-09：裁决人与复核人不能是同一个人
    @Test
    void same_admin_cannot_review_own_verdict() {
        User buyer = register("dispute_sep_buyer");
        User seller = register("dispute_sep_seller");
        TradeOrder order = inProgressOrder(buyer, seller, "裁决分离");
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "货不对板"));
        User admin = admin();

        Verdict verdict = verdictService.create(dispute.getId(), VerdictSource.ADMIN,
                new BigDecimal("2.00"), new BigDecimal("3.00"), ReasonCode.QUALITY, "按部分退款处理", admin.getId());

        assertThrows(BizException.class, () -> verdictService.review(verdict.getId(), admin.getId()));
        // 未复核的单绝不能执行
        assertThrows(BizException.class, () -> verdictService.execute(verdict.getId(), admin.getId()));
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getBalance()
                .compareTo(new BigDecimal("95.00")));
    }

    // AC-S4-10：70/30 拆分，两边的钱加起来必须还是订单全额
    @Test
    void split_verdict_conserves_funds() {
        User buyer = register("dispute_split_buyer");
        User seller = register("dispute_split_seller");
        TradeOrder order = inProgressOrder(buyer, seller, "按比例裁决");
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "部分不符"));
        User admin = admin();
        User reviewer = secondAdmin("dispute_reviewer_a");

        Verdict verdict = verdictService.create(dispute.getId(), VerdictSource.ADMIN,
                new BigDecimal("1.50"), new BigDecimal("3.50"), ReasonCode.QUALITY,
                "交付了部分内容，按 70% 退款", admin.getId());
        verdictService.review(verdict.getId(), reviewer.getId());
        Verdict executed = verdictService.execute(verdict.getId(), reviewer.getId());

        assertEquals(VerdictStatus.EXECUTED, executed.getStatus());
        // 买家：可用 95 -> 98.50，冻结 5 -> 0
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getBalance()
                .compareTo(new BigDecimal("98.50")));
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getFrozen().compareTo(BigDecimal.ZERO));
        // 卖家拿到 1.50
        assertEquals(0, walletService.getOrCreate(seller.getId()).getBalance()
                .compareTo(new BigDecimal("1.50")));
        assertEquals(OrderStatus.COMPLETED, orderRepository.findById(order.getId())
                .orElseThrow().getStatus());
        assertEquals(CaseStatus.RESOLVED,
                caseRepository.findById(dispute.getId()).orElseThrow().getStatus());

        // 三条腿都要有据可查：冻结扣减、退款、放款
        var logs = walletService.logs(buyer.getId());
        assertTrue(logs.stream().anyMatch(log -> "REFUND".equals(log.getType())
                && log.getAccount() == WalletAccount.AVAILABLE
                && log.getAmount().compareTo(new BigDecimal("3.50")) == 0));
        assertTrue(logs.stream().anyMatch(log -> "PAY".equals(log.getType())
                && log.getAccount() == WalletAccount.FROZEN
                && log.getAmount().compareTo(new BigDecimal("-5.00")) == 0));
    }

    @Test
    void verdict_amount_must_equal_order_amount() {
        User buyer = register("dispute_sum_buyer");
        User seller = register("dispute_sum_seller");
        TradeOrder order = inProgressOrder(buyer, seller, "金额必须闭合");
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "少给了"));
        User admin = admin();

        assertThrows(BizException.class, () -> verdictService.create(dispute.getId(), VerdictSource.ADMIN,
                new BigDecimal("1.00"), new BigDecimal("1.00"), ReasonCode.OTHER, "金额不足", admin.getId()));
    }

    @Test
    void reject_sends_case_back_to_admin_queue() {
        User buyer = register("dispute_reject_buyer");
        User seller = register("dispute_reject_seller");
        TradeOrder order = inProgressOrder(buyer, seller, "驳回重审");
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "驳回测试"));
        User admin = admin();
        User reviewer = secondAdmin("dispute_reviewer_b");

        Verdict verdict = verdictService.create(dispute.getId(), VerdictSource.ADMIN,
                BigDecimal.ZERO, new BigDecimal("5.00"), ReasonCode.QUALITY, "全额退款", admin.getId());
        verdictService.reject(verdict.getId(), reviewer.getId(), "证据不足，请补充交付记录");

        assertEquals(VerdictStatus.REJECTED,
                verdictRepository.findById(verdict.getId()).orElseThrow().getStatus());
        DisputeCase reloaded = caseRepository.findById(dispute.getId()).orElseThrow();
        assertEquals(CaseStatus.ESCALATED, reloaded.getStatus());
        assertEquals(CaseStage.L3, reloaded.getStage());
        // 解绑后可以重新出单
        Verdict again = verdictService.create(dispute.getId(), VerdictSource.ADMIN,
                new BigDecimal("2.50"), new BigDecimal("2.50"), ReasonCode.QUALITY, "补充后各半", reviewer.getId());
        assertEquals(VerdictStatus.PENDING, again.getStatus());
    }

    @Test
    void withdraw_restores_order_status() {
        User buyer = register("dispute_wd_buyer");
        User seller = register("dispute_wd_seller");
        TradeOrder order = inProgressOrder(buyer, seller, "撤回争议");
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "先撤一下"));

        caseService.withdraw(dispute.getId(), buyer.getId());

        assertEquals(CaseStatus.WITHDRAWN,
                caseRepository.findById(dispute.getId()).orElseThrow().getStatus());
        assertEquals(OrderStatus.IN_PROGRESS,
                orderRepository.findById(order.getId()).orElseThrow().getStatus());
    }

    @Test
    void second_dispute_on_same_order_is_rejected() {
        User buyer = register("dispute_dup_buyer");
        User seller = register("dispute_dup_seller");
        TradeOrder order = inProgressOrder(buyer, seller, "重复争议");
        caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "第一次"));

        assertThrows(BizException.class, () -> caseService.open(order.getId(), seller.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "第二次")));
    }

    @Test
    void after_sale_is_not_open_yet() {
        User buyer = register("dispute_as_buyer");
        User seller = register("dispute_as_seller");
        TradeOrder order = inProgressOrder(buyer, seller, "售后未开放");

        assertThrows(BizException.class, () -> caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.AFTER_SALE, ReasonCode.QUALITY, DamageLevel.MAJOR, "事后才发现")));
    }

    private User secondAdmin(String username) {
        User user = register(username);
        jdbcTemplate.update("update t_user set role = 'ADMIN' where id = ?", user.getId());
        return user;
    }

    private User admin() {
        return userRepository.findByUsername("admin").orElseThrow();
    }

    private TradeOrder inProgressOrder(User buyer, User seller, String title) {
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("争议测试");
        request.setPrice(new BigDecimal("5.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder order = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        return orderService.accept(order.getId(), seller.getId());
    }

    private User register(String username) {
        return userService.register(username, "123456", "123456", "争议测试");
    }

    @SuppressWarnings("unused")
    private List<CaseEvidence> evidences(Long caseId) {
        return evidenceRepository.findByCaseIdOrderByIdAsc(caseId);
    }
}
