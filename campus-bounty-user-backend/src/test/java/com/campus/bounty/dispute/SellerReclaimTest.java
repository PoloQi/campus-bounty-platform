package com.campus.bounty.dispute;

import com.campus.bounty.common.BizException;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.RefundClaim;
import com.campus.bounty.trade.RefundClaimRepository;
import com.campus.bounty.trade.RefundClaimService;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.trade.TradeOrderService;
import com.campus.bounty.trade.TradePost;
import com.campus.bounty.trade.TradePostService;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.trade.dto.RefundClaimReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 卖家申诉：系统自动退款之后，给接单者一个说理的地方。
 *
 * <p>这是上一版「超时自动退款」的配套：自动退款剥夺了卖家的抗辩机会，
 * 如果不给通道，一个按时交付、只是没看到通知的人就只能认亏。
 *
 * <p>三条线要守住：
 * <ol>
 *   <li>只对「系统超时自动退款」开放——协商一致退的款是他自己点头的，裁决退的款有复核通道；</li>
 *   <li>追回只能动买家<b>可用余额</b>，不能去碰早已清零的冻结款；</li>
 *   <li>买家余额不够时，追到多少算多少，差额挂成欠款，案件照常结案。</li>
 * </ol>
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class SellerReclaimTest {
    @Autowired RefundClaimService claimService;
    @Autowired RefundClaimRepository claimRepository;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired TradePostService postService;
    @Autowired DisputeCaseService caseService;
    @Autowired DisputeCaseRepository caseRepository;
    @Autowired VerdictService verdictService;
    @Autowired PenaltyRepository penaltyRepository;
    @Autowired WalletService walletService;
    @Autowired UserService userService;
    @Autowired UserRepository userRepository;
    @Autowired JdbcClient jdbc;

    @Test
    void seller_can_reclaim_after_auto_refund() {
        Scene scene = autoRefundedOrder("自动退款后申诉");

        DisputeCase dispute = caseService.open(scene.orderId, scene.seller.getId(), reclaim("我已经按时交付了"));

        DisputeCase saved = caseRepository.findById(dispute.getId()).orElseThrow();
        assertEquals(CaseType.RECLAIM, saved.getCaseType());
        assertEquals(CaseStage.L3, saved.getStage(), "钱已经离场，只能由管理员复核，不再召集陪审员");
        assertEquals(PartyRole.SELLER, saved.getAppellantRole());
        assertEquals("CANCELLED", saved.getFromStatus(), "追回结束或撤案后要回到已取消");
        assertEquals(OrderStatus.RECLAIMING, order(scene.orderId).getStatus());
    }

    @Test
    void verdict_claws_money_back_from_buyer_balance() {
        Scene scene = autoRefundedOrder("追回全额");
        DisputeCase dispute = caseService.open(scene.orderId, scene.seller.getId(), reclaim("交付凭证在此"));

        executeVerdict(dispute.getId(), new BigDecimal("10.00"), new BigDecimal("0.00"), "ab_reviewer");

        TradeOrder settled = order(scene.orderId);
        assertEquals(OrderStatus.CANCELLED, settled.getStatus(), "追回之后订单仍是已取消");
        assertEquals(0, settled.getRefundedAmount().signum(), "追回多少就减多少已退额");
        assertEquals(0, walletService.getOrCreate(scene.buyer.getId()).getBalance()
                .compareTo(new BigDecimal("90.00")), "买家被划走 10 元");
        assertEquals(0, walletService.getOrCreate(scene.seller.getId()).getBalance()
                .compareTo(new BigDecimal("10.00")), "卖家拿回赏金");
        assertEquals(0, walletService.getOrCreate(scene.buyer.getId()).getFrozen().signum(),
                "全程不碰冻结款——这笔钱早就离开托管了");
    }

    @Test
    void partial_reclaim_leaves_the_rest_with_the_buyer() {
        Scene scene = autoRefundedOrder("部分追回");
        DisputeCase dispute = caseService.open(scene.orderId, scene.seller.getId(), reclaim("部分工作已交付"));

        executeVerdict(dispute.getId(), new BigDecimal("4.00"), new BigDecimal("6.00"), "ab_partial_reviewer");

        assertEquals(0, walletService.getOrCreate(scene.buyer.getId()).getBalance()
                .compareTo(new BigDecimal("96.00")));
        assertEquals(0, walletService.getOrCreate(scene.seller.getId()).getBalance()
                .compareTo(new BigDecimal("4.00")));
        assertEquals(0, order(scene.orderId).getRefundedAmount().compareTo(new BigDecimal("6.00")));
    }

    @Test
    void shortfall_becomes_a_penalty_debt() {
        Scene scene = autoRefundedOrder("追回余额不足");
        // 买家把钱花掉，只剩 3 元
        walletService.moveAvailableUpTo(scene.buyer.getId(), register("ab_sink").getId(),
                new BigDecimal("97.00"), null, "TEST_OUT", "TEST_IN", "腾空买家余额");
        DisputeCase dispute = caseService.open(scene.orderId, scene.seller.getId(), reclaim("我已交付"));

        executeVerdict(dispute.getId(), new BigDecimal("10.00"), new BigDecimal("0.00"), "ab_debt_reviewer");

        assertEquals(0, walletService.getOrCreate(scene.seller.getId()).getBalance()
                .compareTo(new BigDecimal("3.00")), "只能追到买家余额为止");
        Penalty debt = penaltyRepository.findByVerdictIdOrderByIdAsc(
                        verdictRepositoryIdOf(dispute.getId())).stream()
                .filter(item -> Penalty.TYPE_COMPENSATE.equals(item.getType()))
                .findFirst().orElseThrow();
        assertEquals(0, debt.getAmount().compareTo(new BigDecimal("7.00")));
        assertEquals("PENDING", debt.getRecoverStatus());
        assertEquals(scene.buyer.getId(), debt.getUserId(), "欠款挂在买家名下");
    }

    @Test
    void only_auto_refunded_orders_can_be_reclaimed() {
        Scene scene = agreedRefundOrder("协商一致不能反悔");
        BizException error = assertThrows(BizException.class,
                () -> caseService.open(scene.orderId, scene.seller.getId(), reclaim("我后悔了")));
        assertTrue(error.getMessage().contains("自动退款"), "要说清为什么不能申诉");
    }

    @Test
    void buyer_cannot_reclaim_and_deadline_is_enforced() {
        Scene scene = autoRefundedOrder("申诉权限与期限");
        assertThrows(BizException.class,
                () -> caseService.open(scene.orderId, scene.buyer.getId(), reclaim("我替卖家申诉")),
                "只有接单者可以申诉退款决定");

        RefundClaim claim = claimRepository.findFirstByOrderIdOrderByIdDesc(scene.orderId).orElseThrow();
        claim.setClosedAt(LocalDateTime.now().minusDays(8));
        claimRepository.saveAndFlush(claim);
        BizException error = assertThrows(BizException.class,
                () -> caseService.open(scene.orderId, scene.seller.getId(), reclaim("过了很久才想起来")));
        assertTrue(error.getMessage().contains("7 天"));
    }

    @Test
    void same_refund_can_only_be_reclaimed_once() {
        Scene scene = autoRefundedOrder("只能申诉一次");
        DisputeCase dispute = caseService.open(scene.orderId, scene.seller.getId(), reclaim("第一次"));
        caseService.withdraw(dispute.getId(), scene.seller.getId());
        assertEquals(OrderStatus.CANCELLED, order(scene.orderId).getStatus(), "撤案后订单回到已取消");

        assertThrows(BizException.class,
                () -> caseService.open(scene.orderId, scene.seller.getId(), reclaim("再来一次")),
                "判过就不能再开庭，否则管理员会被拖死");
    }

    private void executeVerdict(Long caseId, BigDecimal release, BigDecimal refund, String reviewerPrefix) {
        Verdict verdict = verdictService.create(caseId, VerdictSource.ADMIN, release, refund,
                ReasonCode.ABUSE, "按交付凭证判定", admin().getId());
        verdictService.review(verdict.getId(), secondAdmin(reviewerPrefix).getId());
        verdictService.execute(verdict.getId(), admin().getId());
    }

    private Long verdictRepositoryIdOf(Long caseId) {
        return caseRepository.findById(caseId).orElseThrow().getVerdictId();
    }

    private record Scene(Long orderId, User buyer, User seller) {
    }

    private OpenDisputeReq reclaim(String reason) {
        return new OpenDisputeReq(CaseType.RECLAIM, ReasonCode.ABUSE, DamageLevel.MAJOR, reason);
    }

    private TradeOrder order(Long orderId) {
        return orderRepository.findById(orderId).orElseThrow();
    }

    /** 充值 100 → 发单 10 → 接单 → 买家申请退款 → 超时系统自动退款 */
    private Scene autoRefundedOrder(String title) {
        Scene scene = ongoingOrder(title);
        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(),
                new RefundClaimReq(null, ReasonCode.QUALITY, DamageLevel.MAJOR, null, "一直没收到东西"));
        RefundClaim stored = claimRepository.findById(claim.getId()).orElseThrow();
        stored.setRespondDeadline(LocalDateTime.now().minusMinutes(1));
        claimRepository.saveAndFlush(stored);
        assertTrue(claimService.expireIfDue(claim.getId()));
        assertEquals(OrderStatus.CANCELLED, order(scene.orderId).getStatus());
        return scene;
    }

    /** 卖家主动同意退款：这条路不该有申诉入口 */
    private Scene agreedRefundOrder(String title) {
        Scene scene = ongoingOrder(title);
        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(),
                new RefundClaimReq(null, ReasonCode.QUALITY, DamageLevel.MAJOR, null, "说好退我的"));
        claimService.agree(claim.getId(), scene.seller.getId(), "行，退你");
        assertEquals(OrderStatus.CANCELLED, order(scene.orderId).getStatus());
        return scene;
    }

    private Scene ongoingOrder(String title) {
        User buyer = register("ab_buyer");
        User seller = register("ab_seller");
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("申诉用例");
        request.setPrice(new BigDecimal("10.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder pending = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        TradeOrder accepted = orderService.accept(pending.getId(), seller.getId());
        return new Scene(accepted.getId(), buyer, seller);
    }

    private User register(String prefix) {
        return userService.register(prefix + "_" + System.nanoTime(), "123456", "123456", "申诉测试");
    }

    private User admin() {
        return userRepository.findByUsername("admin").orElseThrow();
    }

    private User secondAdmin(String prefix) {
        User user = register(prefix);
        jdbc.sql("update t_user set role = 'ADMIN' where id = :id").param("id", user.getId()).update();
        return user;
    }
}
