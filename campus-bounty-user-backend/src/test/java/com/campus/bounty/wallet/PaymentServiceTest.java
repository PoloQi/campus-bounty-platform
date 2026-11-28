package com.campus.bounty.wallet;

import com.campus.bounty.common.BizException;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 支付单验收测试，对应 AC-S4-01（充值幂等）与风控限额。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class PaymentServiceTest {
    @Autowired PaymentService paymentService;
    @Autowired PaymentOrderRepository paymentOrderRepository;
    @Autowired WalletService walletService;
    @Autowired UserService userService;

    @Test
    void repeated_callback_credits_balance_only_once() {
        User user = register("pay_idempotent");
        PaymentOrder order = paymentService.createRecharge(user.getId(), money("50.00"), "key-callback");

        paymentService.callback(order.getOrderNo(), "TXN-CALLBACK-1", money("50.00"));
        paymentService.callback(order.getOrderNo(), "TXN-CALLBACK-1", money("50.00"));
        paymentService.callback(order.getOrderNo(), "TXN-CALLBACK-1", money("50.00"));

        assertMoney("50.00", walletService.getOrCreate(user.getId()).getBalance());
        assertEquals(1, rechargeLogCount(user.getId()));
        assertEquals(PaymentStatus.PAID,
                paymentOrderRepository.findByOrderNo(order.getOrderNo()).orElseThrow().getStatus());
    }

    @Test
    void same_idempotency_key_reuses_the_same_order() {
        User user = register("pay_same_key");
        PaymentOrder first = paymentService.createRecharge(user.getId(), money("20.00"), "key-reuse");
        PaymentOrder second = paymentService.createRecharge(user.getId(), money("20.00"), "key-reuse");

        assertEquals(first.getOrderNo(), second.getOrderNo());
        assertEquals(1, paymentOrderRepository.findByUserIdOrderByIdDesc(user.getId()).size());
    }

    @Test
    void created_order_does_not_touch_balance_until_callback() {
        User user = register("pay_two_step");
        PaymentOrder order = paymentService.createRecharge(user.getId(), money("30.00"), "key-two-step");

        assertMoney("0.00", walletService.getOrCreate(user.getId()).getBalance());
        assertEquals(0, rechargeLogCount(user.getId()));

        paymentService.callback(order.getOrderNo(), "TXN-TWO-STEP", money("30.00"));

        assertMoney("30.00", walletService.getOrCreate(user.getId()).getBalance());
        assertEquals(1, rechargeLogCount(user.getId()));
    }

    @Test
    void single_recharge_limit_is_enforced_before_any_ledger_entry() {
        User user = register("pay_single_limit");

        assertThrows(BizException.class,
                () -> paymentService.createRecharge(user.getId(), money("500.01"), "key-single"));

        assertMoney("0.00", walletService.getOrCreate(user.getId()).getBalance());
        assertEquals(0, paymentOrderRepository.findByUserIdOrderByIdDesc(user.getId()).size());
    }

    @Test
    void daily_recharge_limit_is_enforced() {
        User user = register("pay_daily_limit");
        for (int i = 0; i < 4; i++) {
            paymentService.rechargeNow(user.getId(), money("500.00"), "key-daily-" + i);
        }
        assertMoney("2000.00", walletService.getOrCreate(user.getId()).getBalance());

        assertThrows(BizException.class,
                () -> paymentService.rechargeNow(user.getId(), money("1.00"), "key-daily-over"));

        assertMoney("2000.00", walletService.getOrCreate(user.getId()).getBalance());
    }

    @Test
    void callback_with_mismatched_amount_is_rejected() {
        User user = register("pay_amount_mismatch");
        PaymentOrder order = paymentService.createRecharge(user.getId(), money("40.00"), "key-mismatch");

        assertThrows(BizException.class,
                () -> paymentService.callback(order.getOrderNo(), "TXN-MISMATCH", money("39.99")));

        assertMoney("0.00", walletService.getOrCreate(user.getId()).getBalance());
    }

    @Test
    void recharge_now_keeps_legacy_endpoint_working_through_a_payment_order() {
        User user = register("pay_legacy_instant");

        Wallet wallet = paymentService.rechargeNow(user.getId(), money("15.00"), null);

        assertMoney("15.00", wallet.getBalance());
        assertEquals(1, rechargeLogCount(user.getId()));
        PaymentOrder order = paymentOrderRepository.findByUserIdOrderByIdDesc(user.getId()).get(0);
        assertEquals(PaymentStatus.PAID, order.getStatus());
    }

    private long rechargeLogCount(Long userId) {
        return walletService.logs(userId).stream()
                .filter(log -> "RECHARGE".equals(log.getType()))
                .count();
    }

    private BigDecimal money(String value) {
        return new BigDecimal(value);
    }

    private User register(String username) {
        return userService.register(username, "123456", "123456", "支付测试");
    }

    private void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual));
    }
}
