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
import com.campus.bounty.wallet.WalletLogRepository;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S5-08 处罚与追偿。
 *
 * <p>追偿是唯一允许"从别人口袋里拿钱"的动作，所以三件事必须同时成立：
 * 两条腿记账（有出必有进）、总额守恒（平台不经手销毁）、余额永不为负（欠款挂账，不硬扣）。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class PenaltyRecoveryTest {
    @Autowired WalletService walletService;
    @Autowired WalletLogRepository walletLogRepository;
    @Autowired PenaltyService penaltyService;
    @Autowired PenaltyRepository penaltyRepository;
    @Autowired VerdictService verdictService;
    @Autowired DisputeCaseService caseService;
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired UserService userService;
    @Autowired UserRepository userRepository;
    @Autowired JdbcClient jdbc;

    @Test
    void transfer_writes_two_legs_and_conserves_total() {
        User seller = register("pen_from");
        User buyer = register("pen_to");
        walletService.recharge(seller.getId(), new BigDecimal("5.00"));
        BigDecimal before = pairTotal(seller, buyer);

        BigDecimal actual = walletService.moveAvailableUpTo(seller.getId(), buyer.getId(),
                new BigDecimal("3.00"), 770001L, "RECOVER", "REFUND", "测试追偿");

        assertEquals(0, actual.compareTo(new BigDecimal("3.00")));
        // 只比这两个人的合计：全局余额会被并行用例影响，那不是本用例要证明的事
        assertEquals(0, pairTotal(seller, buyer).compareTo(before), "转移不得改变总量");
        assertEquals(2, walletLogRepository.countByOrderIdAndTypeIn(770001L, List.of("RECOVER", "REFUND")));
        assertEquals(0, walletService.getOrCreate(seller.getId()).getBalance()
                .compareTo(new BigDecimal("2.00")));
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getBalance()
                .compareTo(new BigDecimal("3.00")));
    }

    @Test
    void transfer_caps_at_available_balance_and_never_goes_negative() {
        User seller = register("pen_cap_from");
        User buyer = register("pen_cap_to");
        walletService.recharge(seller.getId(), new BigDecimal("2.00"));

        BigDecimal actual = walletService.moveAvailableUpTo(seller.getId(), buyer.getId(),
                new BigDecimal("5.00"), 770002L, "RECOVER", "REFUND", "余额不足");

        assertEquals(0, actual.compareTo(new BigDecimal("2.00")));
        assertTrue(walletService.getOrCreate(seller.getId()).getBalance().signum() >= 0);
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getBalance()
                .compareTo(new BigDecimal("2.00")));
    }

    @Test
    void transfer_rejects_self_and_non_positive_amount() {
        User user = register("pen_self");

        assertThrows(BizException.class, () -> walletService.moveAvailableUpTo(user.getId(), user.getId(),
                new BigDecimal("1.00"), 770003L, "RECOVER", "REFUND", "自转"));
        assertEquals(0, walletService.moveAvailableUpTo(user.getId(), register("pen_self_to").getId(),
                BigDecimal.ZERO, 770004L, "RECOVER", "REFUND", "零元").signum());
    }

    @Test
    void executed_verdict_creates_credit_deduction_for_seller() {
        User buyer = register("pen_deduct_buyer");
        User seller = register("pen_deduct_seller");
        DisputeCase dispute = dispute(buyer, seller, "质量问题扣信用分");

        Verdict verdict = verdictService.create(dispute.getId(), VerdictSource.ADMIN,
                new BigDecimal("2.50"), new BigDecimal("2.50"), ReasonCode.QUALITY,
                "质量问题，退一半", admin().getId(),
                new VerdictFacts(Liability.SELLER, DamageLevel.MAJOR, "QUALITY_MAJOR", 1,
                        new BigDecimal("0.50")));
        verdictService.review(verdict.getId(), secondAdmin("pen_reviewer").getId());
        verdictService.execute(verdict.getId(), admin().getId());

        List<Penalty> penalties = penaltyRepository.findByVerdictIdOrderByIdAsc(verdict.getId());
        assertEquals(1, penalties.size(), "一次判责只落一条信用事件");
        Penalty penalty = penalties.get(0);
        assertEquals(seller.getId(), penalty.getUserId(), "扣的是违约方，不是受损方");
        assertEquals("CREDIT_DEDUCT", penalty.getType());
        assertEquals(0, penalty.getCreditDelta().compareTo(new BigDecimal("-6")), "MAJOR 扣 6 分");
        assertEquals("NONE", penalty.getRecoverStatus(), "扣分不涉及资金追偿");
    }

    @Test
    void force_majeure_verdict_does_not_deduct_credit() {
        User buyer = register("pen_fm_buyer");
        User seller = register("pen_fm_seller");
        DisputeCase dispute = dispute(buyer, seller, "不可抗力不扣分");

        Verdict verdict = verdictService.create(dispute.getId(), VerdictSource.ADMIN,
                BigDecimal.ZERO, new BigDecimal("5.00"), ReasonCode.QUALITY,
                "突发封控，双方均无过错", admin().getId(),
                new VerdictFacts(Liability.FORCE_MAJEURE, DamageLevel.TOTAL, null, null, null));
        verdictService.review(verdict.getId(), secondAdmin("pen_fm_reviewer").getId());
        verdictService.execute(verdict.getId(), admin().getId());

        assertEquals(0, penaltyRepository.findByVerdictIdOrderByIdAsc(verdict.getId()).size(),
                "不可抗力全额退，但谁都没违约，不该留信用污点");
    }

    @Test
    void partial_recovery_is_recorded_and_can_be_recovered_again() {
        User buyer = register("pen_partial_buyer");
        User seller = register("pen_partial_seller");
        DisputeCase dispute = dispute(buyer, seller, "分次追偿");
        TradeOrder order = orderRepository.findById(dispute.getOrderId()).orElseThrow();
        // 卖家先有钱，但不够一次还清：余额 2.50，欠 5.00
        walletService.recharge(seller.getId(), new BigDecimal("2.50"));

        Penalty penalty = penaltyService.recordCompensation(seller.getId(), dispute.getId(),
                order.getId(), null, new BigDecimal("5.00"), "平台先行垫付后的追偿");
        assertNotNull(penalty.getId());
        assertEquals("PENDING", penalty.getRecoverStatus());

        Penalty first = penaltyService.recover(penalty.getId(), admin().getId());
        assertEquals("PARTIAL", first.getRecoverStatus());
        assertEquals(0, first.getRecoveredAmount().compareTo(new BigDecimal("2.50")));
        assertEquals(0, walletService.getOrCreate(seller.getId()).getBalance().signum());

        walletService.recharge(seller.getId(), new BigDecimal("2.50"));
        Penalty second = penaltyService.recover(penalty.getId(), admin().getId());
        assertEquals("DONE", second.getRecoverStatus());
        assertEquals(0, second.getRecoveredAmount().compareTo(new BigDecimal("5.00")));
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getBalance()
                .compareTo(new BigDecimal("100.00")));

        // 已结清的欠款再点一次追偿不能重复扣钱
        Penalty again = penaltyService.recover(penalty.getId(), admin().getId());
        assertEquals("DONE", again.getRecoverStatus());
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getBalance()
                .compareTo(new BigDecimal("100.00")));
    }

    @Test
    void recovery_without_order_is_rejected() {
        User seller = register("pen_noorder");

        Penalty penalty = penaltyService.recordCompensation(seller.getId(), null, null, null,
                new BigDecimal("3.00"), "没有订单的欠款");

        assertThrows(BizException.class, () -> penaltyService.recover(penalty.getId(), admin().getId()));
    }

    private BigDecimal pairTotal(User first, User second) {
        return walletService.getOrCreate(first.getId()).getBalance()
                .add(walletService.getOrCreate(second.getId()).getBalance());
    }

    private DisputeCase dispute(User buyer, User seller, String title) {
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("处罚追偿用例");
        request.setPrice(new BigDecimal("5.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder pending = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        TradeOrder order = orderService.accept(pending.getId(), seller.getId());
        return caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "质量问题"));
    }

    private User register(String username) {
        return userService.register(username + "_" + System.nanoTime(), "123456", "123456", "追偿测试");
    }

    private User admin() {
        return userRepository.findByUsername("admin").orElseThrow();
    }

    private User secondAdmin(String username) {
        User user = register(username);
        jdbc.sql("update t_user set role = 'ADMIN' where id = :id")
                .param("id", user.getId()).update();
        return user;
    }
}
