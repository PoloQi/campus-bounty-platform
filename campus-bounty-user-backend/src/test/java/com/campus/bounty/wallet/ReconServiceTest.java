package com.campus.bounty.wallet;

import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 对账验收测试，对应 AC-S4-02（双分录自洽）与 AC-S4-03（对账发现篡改）。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class ReconServiceTest {
    @Autowired ReconService reconService;
    @Autowired ReconResultRepository reconResultRepository;
    @Autowired WalletService walletService;
    @Autowired WalletRepository walletRepository;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired UserService userService;

    @Test
    void balanced_when_frozen_amount_matches_inflight_orders() {
        User buyer = register("recon_ok_buyer");
        User seller = register("recon_ok_seller");
        walletService.recharge(buyer.getId(), money("100.00"));
        TradeOrder order = inflightOrder(buyer, seller, "40.00");
        walletService.freeze(buyer.getId(), money("40.00"), order.getId());

        ReconResult result = reconService.run(LocalDate.now());

        assertEquals("BALANCED", result.getStatus());
        assertMoney("0.00", result.getDiff());
        assertMoney("40.00", result.getFrozenSum());
        assertMoney("40.00", result.getInflightSum());
        assertMoney("40.00", result.getEscrowSum());
        assertEquals(0, result.getUserMismatchCount());
        assertNull(result.getDetail());
    }

    @Test
    void detects_a_manually_tampered_balance() {
        User buyer = register("recon_tamper_buyer");
        walletService.recharge(buyer.getId(), money("100.00"));
        Wallet wallet = walletRepository.findByUserId(buyer.getId()).orElseThrow();
        wallet.setBalance(wallet.getBalance().add(money("1.00")));
        walletRepository.saveAndFlush(wallet);

        ReconResult result = reconService.run(LocalDate.now());

        assertEquals("DIFF", result.getStatus());
        assertEquals(1, result.getUserMismatchCount());
        assertNotNull(result.getDetail());
    }

    @Test
    void detects_frozen_money_without_a_matching_inflight_order() {
        User buyer = register("recon_orphan_buyer");
        walletService.recharge(buyer.getId(), money("100.00"));
        // 冻结了 40，但没有对应订单：户内自洽（分录==快照），总量不平
        walletService.freeze(buyer.getId(), money("40.00"), 777L);

        ReconResult result = reconService.run(LocalDate.now());

        assertEquals("DIFF", result.getStatus());
        assertMoney("40.00", result.getDiff());
        // 户内是平的，说明差异不是记账错误而是订单侧缺失
        assertEquals(0, result.getUserMismatchCount());
    }

    @Test
    void rerunning_the_same_day_overwrites_instead_of_duplicating() {
        User buyer = register("recon_rerun_buyer");
        walletService.recharge(buyer.getId(), money("10.00"));
        LocalDate bizDate = LocalDate.now();

        reconService.run(bizDate);
        reconService.run(bizDate);

        assertEquals(1, reconResultRepository.findAll().stream()
                .filter(item -> bizDate.equals(item.getBizDate()))
                .count());
    }

    private TradeOrder inflightOrder(User buyer, User seller, String amount) {
        TradeOrder order = new TradeOrder();
        order.setPostId(999L);
        order.setBuyerId(buyer.getId());
        order.setSellerId(seller.getId());
        order.setAmount(new BigDecimal(amount));
        order.setStatus(OrderStatus.IN_PROGRESS);
        return orderRepository.save(order);
    }

    private BigDecimal money(String value) {
        return new BigDecimal(value);
    }

    private User register(String username) {
        return userService.register(username, "123456", "123456", "对账测试");
    }

    private void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual));
    }
}
