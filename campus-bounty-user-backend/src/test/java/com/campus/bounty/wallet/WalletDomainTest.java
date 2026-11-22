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
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 钱包领域测试。
 *
 * <p>S4 起每个资金动作记两条腿（AVAILABLE / FROZEN），因此断言方式从
 * "最后一条流水是什么"改为"两个账户的累计分别等于余额和冻结额"——
 * 后者才是真正需要守住的不变量，也不怕以后再加账户。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class WalletDomainTest {
    private static final BigDecimal AMOUNT = new BigDecimal("50.00");

    @Autowired WalletService walletService;
    @Autowired UserService userService;

    @Test
    void freeze_moves_balance_to_frozen_and_writes_both_ledger_legs() {
        User user = register("wallet_domain_freeze");
        walletService.recharge(user.getId(), new BigDecimal("100.00"));

        walletService.freeze(user.getId(), AMOUNT, 101L);

        Wallet wallet = walletService.getOrCreate(user.getId());
        assertMoney("50.00", wallet.getBalance());
        assertMoney("50.00", wallet.getFrozen());

        WalletLog availableLeg = latestLogOf(user.getId(), WalletAccount.AVAILABLE);
        assertEquals("FREEZE", availableLeg.getType());
        assertMoney("-50.00", availableLeg.getAmount());
        assertMoney("50.00", availableLeg.getBalanceAfter());
        assertMoney("50.00", availableLeg.getFrozenAfter());
        assertEquals(101L, availableLeg.getOrderId());

        WalletLog frozenLeg = latestLogOf(user.getId(), WalletAccount.FROZEN);
        assertEquals("FREEZE", frozenLeg.getType());
        assertMoney("50.00", frozenLeg.getAmount());

        // 双分录自洽：两个账户的累计值必须分别等于钱包快照
        assertMoney("50.00", totalOf(user.getId(), WalletAccount.AVAILABLE));
        assertMoney("50.00", totalOf(user.getId(), WalletAccount.FROZEN));
    }

    @Test
    void freeze_rejects_insufficient_balance_without_partial_changes() {
        User user = register("wallet_domain_insufficient");
        walletService.recharge(user.getId(), new BigDecimal("10.00"));

        assertThrows(BizException.class, () -> walletService.freeze(user.getId(), AMOUNT, 102L));

        Wallet wallet = walletService.getOrCreate(user.getId());
        assertMoney("10.00", wallet.getBalance());
        assertMoney("0", wallet.getFrozen());
        // 失败不应留下任何冻结流水，只剩那笔充值
        assertEquals(1, walletService.logs(user.getId()).size());
    }

    @Test
    void unfreeze_returns_money_and_writes_both_ledger_legs() {
        User user = register("wallet_domain_unfreeze");
        walletService.recharge(user.getId(), new BigDecimal("100.00"));
        walletService.freeze(user.getId(), AMOUNT, 103L);

        walletService.unfreeze(user.getId(), AMOUNT, 103L);

        Wallet wallet = walletService.getOrCreate(user.getId());
        assertMoney("100.00", wallet.getBalance());
        assertMoney("0", wallet.getFrozen());

        WalletLog availableLeg = latestLogOf(user.getId(), WalletAccount.AVAILABLE);
        assertEquals("UNFREEZE", availableLeg.getType());
        assertMoney("50.00", availableLeg.getAmount());
        assertMoney("100.00", availableLeg.getBalanceAfter());
        assertEquals(103L, availableLeg.getOrderId());

        // 冻了又退，两个账户都应回到冻结前的值
        assertMoney("100.00", totalOf(user.getId(), WalletAccount.AVAILABLE));
        assertMoney("0.00", totalOf(user.getId(), WalletAccount.FROZEN));
    }

    @Test
    void unfreeze_rejects_more_than_frozen_amount() {
        User user = register("wallet_domain_unfreeze_invalid");
        walletService.recharge(user.getId(), new BigDecimal("100.00"));
        walletService.freeze(user.getId(), new BigDecimal("10.00"), 104L);

        assertThrows(BizException.class, () -> walletService.unfreeze(user.getId(), AMOUNT, 104L));

        Wallet wallet = walletService.getOrCreate(user.getId());
        assertMoney("90.00", wallet.getBalance());
        assertMoney("10.00", wallet.getFrozen());
        // 充值 1 条 + 冻结 2 条
        assertEquals(3, walletService.logs(user.getId()).size());
    }

    @Test
    void settle_pays_seller_from_buyer_frozen_and_conserves_money() {
        User buyer = register("wallet_domain_buyer");
        User seller = register("wallet_domain_seller");
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        walletService.freeze(buyer.getId(), AMOUNT, 105L);

        walletService.settle(buyer.getId(), seller.getId(), AMOUNT, 105L);

        Wallet buyerWallet = walletService.getOrCreate(buyer.getId());
        Wallet sellerWallet = walletService.getOrCreate(seller.getId());
        assertMoney("50.00", buyerWallet.getBalance());
        assertMoney("0", buyerWallet.getFrozen());
        assertMoney("50.00", sellerWallet.getBalance());
        assertMoney("0", sellerWallet.getFrozen());
        assertMoney("100.00", buyerWallet.getBalance().add(buyerWallet.getFrozen())
                .add(sellerWallet.getBalance()).add(sellerWallet.getFrozen()));

        // 买家这条腿现在记在 FROZEN 账户上，金额为负：冻结余额为什么减少，有据可查
        WalletLog pay = latestLogOf(buyer.getId(), WalletAccount.FROZEN);
        assertEquals("PAY", pay.getType());
        assertMoney("-50.00", pay.getAmount());
        assertMoney("50.00", pay.getBalanceAfter());
        assertMoney("0.00", pay.getFrozenAfter());
        assertEquals(105L, pay.getOrderId());
        assertMoney("0.00", totalOf(buyer.getId(), WalletAccount.FROZEN));

        WalletLog income = latestLogOf(seller.getId(), WalletAccount.AVAILABLE);
        assertEquals("INCOME", income.getType());
        assertMoney("50.00", income.getAmount());
        assertMoney("50.00", income.getBalanceAfter());
        assertEquals(105L, income.getOrderId());
    }

    @Test
    void settle_rejects_invalid_frozen_amount_without_crediting_seller() {
        User buyer = register("wallet_domain_settle_buyer");
        User seller = register("wallet_domain_settle_seller");
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        walletService.freeze(buyer.getId(), new BigDecimal("10.00"), 106L);

        assertThrows(BizException.class,
                () -> walletService.settle(buyer.getId(), seller.getId(), AMOUNT, 106L));

        Wallet buyerWallet = walletService.getOrCreate(buyer.getId());
        assertMoney("90.00", buyerWallet.getBalance());
        assertMoney("10.00", buyerWallet.getFrozen());
        assertMoney("0", walletService.getOrCreate(seller.getId()).getBalance());
        // 充值 1 条 + 冻结 2 条，失败的结算不留流水
        assertEquals(3, walletService.logs(buyer.getId()).size());
        assertEquals(0, walletService.logs(seller.getId()).size());
    }

    @Test
    void domain_methods_reject_non_positive_and_excess_precision_amounts() {
        User buyer = register("wallet_domain_amount_buyer");
        User seller = register("wallet_domain_amount_seller");
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        BigDecimal invalid = new BigDecimal("0.001");

        assertThrows(BizException.class, () -> walletService.freeze(buyer.getId(), invalid, 107L));
        assertThrows(BizException.class, () -> walletService.unfreeze(buyer.getId(), invalid, 107L));
        assertThrows(BizException.class,
                () -> walletService.settle(buyer.getId(), seller.getId(), invalid, 107L));
        assertThrows(BizException.class, () -> walletService.freeze(buyer.getId(), BigDecimal.ZERO, 107L));

        assertMoney("100.00", walletService.getOrCreate(buyer.getId()).getBalance());
        assertMoney("0", walletService.getOrCreate(buyer.getId()).getFrozen());
        assertEquals(1, walletService.logs(buyer.getId()).size());
        assertEquals(0, walletService.logs(seller.getId()).size());
    }

    private User register(String username) {
        return userService.register(username, "123456", "123456", "资金测试");
    }

    private WalletLog latestLogOf(Long userId, WalletAccount account) {
        List<WalletLog> logs = walletService.logs(userId);
        return logs.stream()
                .filter(log -> log.getAccount() == account)
                .findFirst()
                .orElseThrow(() -> new AssertionError("没有 " + account + " 账户的流水"));
    }

    private BigDecimal totalOf(Long userId, WalletAccount account) {
        return walletService.logs(userId).stream()
                .filter(log -> log.getAccount() == account)
                .map(WalletLog::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual));
    }
}
