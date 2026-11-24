package com.campus.bounty.dispute;

import com.campus.bounty.common.BizException;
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
import com.campus.bounty.support.DeliveryFixtures;
import com.campus.bounty.wallet.ReconService;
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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S5-06 售后追索：已完成订单在 7 天内还能追一次。
 *
 * <p>关键约束是「钱从哪里来」：订单已完成，托管款早就放给卖家了，
 * 所以售后退款只能从卖家<b>可用余额</b>里扣，不能再去动冻结款——
 * 一旦改动 FROZEN，对账的托管总额就会凭空多出一笔无主资金。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class AfterSaleTest {
    @Autowired DisputeCaseService caseService;
    @Autowired VerdictService verdictService;
    @Autowired PenaltyRepository penaltyRepository;
    @Autowired DisputeCaseRepository caseRepository;
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired WalletService walletService;
    @Autowired UserService userService;
    @Autowired UserRepository userRepository;
    @Autowired ReconService reconService;
    @Autowired PenaltyService penaltyService;
    @Autowired JdbcClient jdbc;

    @Test
    void after_sale_opens_within_seven_days() {
        Scenario scene = completedOrder("售后入口");

        DisputeCase dispute = caseService.open(scene.orderId, scene.buyer.getId(),
                afterSale("完成后发现质量问题"));

        DisputeCase saved = caseRepository.findById(dispute.getId()).orElseThrow();
        assertEquals(CaseType.AFTER_SALE, saved.getCaseType());
        assertEquals(CaseStage.L3, saved.getStage(), "售后不交给社区陪审，直接进管理员");
        assertEquals("COMPLETED", saved.getFromStatus());
        assertEquals(OrderStatus.AFTER_SALE, order(scene.orderId).getStatus());
        assertNotEquals(OrderStatus.DISPUTED, order(scene.orderId).getStatus(), "售后绝不进入争议态");
    }

    @Test
    void after_sale_rejected_after_seven_days() {
        Scenario scene = completedOrder("售后超期");
        TradeOrder order = order(scene.orderId);
        order.setAfterSaleDeadline(LocalDateTime.now().minusMinutes(1));
        orderRepository.saveAndFlush(order);

        assertThrows(BizException.class, () -> caseService.open(scene.orderId, scene.buyer.getId(),
                afterSale("过了很久才想起来")));
        assertEquals(OrderStatus.COMPLETED, order(scene.orderId).getStatus());
    }

    @Test
    void after_sale_rejected_for_order_still_in_progress() {
        User buyer = register("as_progress_buyer");
        User seller = register("as_progress_seller");
        TradeOrder order = inProgressOrder(buyer, seller, "进行中不能售后");

        assertThrows(BizException.class, () -> caseService.open(order.getId(), buyer.getId(),
                afterSale("还没完成就售后")));
    }

    @Test
    void after_sale_rejected_for_seller() {
        Scenario scene = completedOrder("卖家不能售后");

        assertThrows(BizException.class, () -> caseService.open(scene.orderId, scene.seller.getId(),
                afterSale("卖家自己想退")));
    }

    @Test
    void after_sale_refund_comes_from_seller_available_balance() {
        Scenario scene = completedOrder("售后退款");
        // 完成后：买家 90、卖家 10，冻结均为 0
        assertEquals(0, walletService.getOrCreate(scene.seller.getId()).getBalance()
                .compareTo(new BigDecimal("10.00")));

        DisputeCase dispute = caseService.open(scene.orderId, scene.buyer.getId(), afterSale("质量不符"));
        Verdict verdict = verdictService.create(dispute.getId(), VerdictSource.ADMIN,
                new BigDecimal("7.00"), new BigDecimal("3.00"), ReasonCode.QUALITY,
                "部分返工，退三成", admin().getId());
        verdictService.review(verdict.getId(), secondAdmin("as_reviewer").getId());
        verdictService.execute(verdict.getId(), admin().getId());

        assertEquals(0, walletService.getOrCreate(scene.seller.getId()).getBalance()
                .compareTo(new BigDecimal("7.00")), "退款从卖家可用余额扣");
        assertEquals(0, walletService.getOrCreate(scene.buyer.getId()).getBalance()
                .compareTo(new BigDecimal("93.00")));
        TradeOrder settled = order(scene.orderId);
        assertEquals(OrderStatus.COMPLETED, settled.getStatus(), "部分退款后订单回到已完成");
        assertEquals(0, settled.getRefundedAmount().compareTo(new BigDecimal("3.00")));
        assertEquals(0, walletService.getOrCreate(scene.seller.getId()).getFrozen().signum());
    }

    @Test
    void insufficient_balance_records_partial_refund_and_penalty() {
        Scenario scene = completedOrder("售后余额不足");
        // 把卖家的钱挪走，只剩 2 元可扣
        walletService.moveAvailableUpTo(scene.seller.getId(), register("as_sink").getId(),
                new BigDecimal("8.00"), null, "TEST_OUT", "TEST_IN", "腾空余额");

        DisputeCase dispute = caseService.open(scene.orderId, scene.buyer.getId(), afterSale("余额不足"));
        Verdict verdict = verdictService.create(dispute.getId(), VerdictSource.ADMIN,
                BigDecimal.ZERO, new BigDecimal("10.00"), ReasonCode.QUALITY, "全额退款", admin().getId());
        verdictService.review(verdict.getId(), secondAdmin("as_partial_reviewer").getId());
        verdictService.execute(verdict.getId(), admin().getId());

        assertEquals(0, walletService.getOrCreate(scene.buyer.getId()).getBalance()
                .compareTo(new BigDecimal("92.00")), "只退回卖家扣得出来的 2 元");
        TradeOrder settled = order(scene.orderId);
        assertEquals(0, settled.getRefundedAmount().compareTo(new BigDecimal("2.00")));
        assertEquals(OrderStatus.COMPLETED, settled.getStatus(), "部分退款不算已退款");

        List<Penalty> penalties = penaltyRepository.findByVerdictIdOrderByIdAsc(verdict.getId());
        Penalty debt = penalties.stream()
                .filter(item -> Penalty.TYPE_COMPENSATE.equals(item.getType()))
                .findFirst().orElseThrow();
        assertEquals(0, debt.getAmount().compareTo(new BigDecimal("8.00")));
        assertEquals("PENDING", debt.getRecoverStatus());
        assertEquals(scene.seller.getId(), debt.getUserId());
    }

    @Test
    void recovery_converges_order_to_refunded() {
        Scenario scene = completedOrder("追偿补齐");
        walletService.moveAvailableUpTo(scene.seller.getId(), register("as_sink2").getId(),
                new BigDecimal("8.00"), null, "TEST_OUT", "TEST_IN", "腾空余额");
        DisputeCase dispute = caseService.open(scene.orderId, scene.buyer.getId(), afterSale("余额不足"));
        Verdict verdict = verdictService.create(dispute.getId(), VerdictSource.ADMIN,
                BigDecimal.ZERO, new BigDecimal("10.00"), ReasonCode.QUALITY, "全额退款", admin().getId());
        verdictService.review(verdict.getId(), secondAdmin("as_conv_reviewer").getId());
        verdictService.execute(verdict.getId(), admin().getId());

        Penalty debt = penaltyRepository.findByVerdictIdOrderByIdAsc(verdict.getId()).stream()
                .filter(item -> Penalty.TYPE_COMPENSATE.equals(item.getType()))
                .findFirst().orElseThrow();

        walletService.recharge(scene.seller.getId(), new BigDecimal("8.00"));
        penaltyService.recover(debt.getId(), admin().getId());

        TradeOrder settled = order(scene.orderId);
        assertEquals(0, settled.getRefundedAmount().compareTo(new BigDecimal("10.00")));
        assertEquals(OrderStatus.REFUNDED, settled.getStatus(), "钱补齐了，订单才收敛到已退款");
        assertEquals(0, walletService.getOrCreate(scene.buyer.getId()).getBalance()
                .compareTo(new BigDecimal("100.00")));
    }

    @Test
    void withdraw_restores_completed_order() {
        Scenario scene = completedOrder("售后撤回");
        DisputeCase dispute = caseService.open(scene.orderId, scene.buyer.getId(), afterSale("先投诉"));

        caseService.withdraw(dispute.getId(), scene.buyer.getId());

        assertEquals(OrderStatus.COMPLETED, order(scene.orderId).getStatus());
        assertEquals(CaseStatus.WITHDRAWN, caseRepository.findById(dispute.getId()).orElseThrow().getStatus());
    }

    @Test
    void recon_stays_balanced_after_after_sale() {
        Scenario scene = completedOrder("售后对账");
        DisputeCase dispute = caseService.open(scene.orderId, scene.buyer.getId(), afterSale("对账"));
        Verdict verdict = verdictService.create(dispute.getId(), VerdictSource.ADMIN,
                new BigDecimal("7.00"), new BigDecimal("3.00"), ReasonCode.QUALITY, "退三成", admin().getId());
        verdictService.review(verdict.getId(), secondAdmin("as_recon_reviewer").getId());
        verdictService.execute(verdict.getId(), admin().getId());

        assertEquals("BALANCED", reconService.run(java.time.LocalDate.now()).getStatus());
    }

    private OpenDisputeReq afterSale(String reason) {
        return new OpenDisputeReq(CaseType.AFTER_SALE, ReasonCode.QUALITY, DamageLevel.MAJOR, reason);
    }

    private record Scenario(Long orderId, User buyer, User seller) {
    }

    /** 走完整流程到 COMPLETED：充值 100 → 发单 10 → 接单 → 交付 → 确认 */
    private Scenario completedOrder(String title) {
        User buyer = register("as_buyer");
        User seller = register("as_seller");
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("售后用例");
        request.setPrice(new BigDecimal("10.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder pending = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        TradeOrder accepted = orderService.accept(pending.getId(), seller.getId());
        orderService.deliver(accepted.getId(), seller.getId(), DeliveryFixtures.online());
        orderService.confirm(accepted.getId(), buyer.getId());

        TradeOrder done = order(accepted.getId());
        assertEquals(OrderStatus.COMPLETED, done.getStatus());
        assertTrue(done.getAfterSaleDeadline() != null, "完成时就要写售后窗口，否则 7 天后无从判断");
        return new Scenario(accepted.getId(), buyer, seller);
    }

    private TradeOrder inProgressOrder(User buyer, User seller, String title) {
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("售后用例");
        request.setPrice(new BigDecimal("10.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder pending = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        return orderService.accept(pending.getId(), seller.getId());
    }

    private TradeOrder order(Long orderId) {
        return orderRepository.findById(orderId).orElseThrow();
    }

    private User register(String prefix) {
        return userService.register(prefix + "_" + System.nanoTime(), "123456", "123456", "售后测试");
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
