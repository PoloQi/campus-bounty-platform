package com.campus.bounty.wallet;

import com.campus.bounty.common.BizException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class WalletService {
    private static final BigDecimal MAX_SINGLE_AMOUNT = new BigDecimal("99999999.99");

    private final WalletRepository walletRepository;
    private final WalletLogRepository walletLogRepository;
    private final EntityManager entityManager;

    @Transactional
    public Wallet getOrCreate(Long userId) {
        return walletRepository.findByUserId(userId).orElseGet(() -> {
            Wallet wallet = new Wallet();
            wallet.setUserId(userId);
            return walletRepository.save(wallet);
        });
    }

    /**
     * 加锁读必须紧跟一次回读。
     *
     * <p>同一事务里若有人先走过 {@link #getOrCreate}（无锁读），Wallet 已经在持久化上下文里，
     * 而 Hibernate 对已托管实体执行锁定查询时只加锁、不刷新状态——
     * 余额的加减就会加在旧快照上被并发覆盖。记账错误的代价比多一次 SELECT 高得多。
     */
    private Wallet lock(Long userId) {
        return walletRepository.lockByUserId(userId).map(this::reloadUnderLock).orElseGet(() -> {
            Wallet wallet = new Wallet();
            wallet.setUserId(userId);
            return walletRepository.save(wallet);
        });
    }

    private Wallet reloadUnderLock(Wallet wallet) {
        entityManager.refresh(wallet, LockModeType.PESSIMISTIC_WRITE);
        return wallet;
    }

    /**
     * 内部补款入口（管理端调账、测试数据准备）。业务充值一律走 {@link PaymentService}，
     * 由支付单承担单据责任，这里只负责记账。
     */
    @Transactional
    public Wallet recharge(Long userId, BigDecimal amount) {
        return creditRecharge(userId, amount, null);
    }

    /**
     * 充值入账。paymentOrderId 非空时，这笔余额可反查到具体支付单。
     */
    @Transactional
    public Wallet creditRecharge(Long userId, BigDecimal amount, Long paymentOrderId) {
        validateAmount(amount);
        Wallet wallet = lock(userId);
        wallet.setBalance(wallet.getBalance().add(amount));
        Wallet saved = walletRepository.save(wallet);
        walletLogRepository.save(WalletLog.entry(userId, "RECHARGE", WalletAccount.AVAILABLE, amount,
                saved.getBalance(), saved.getFrozen(), null, paymentOrderId,
                paymentOrderId == null ? "充值入账" : "充值入账（支付单 #" + paymentOrderId + "）"));
        return saved;
    }

    /**
     * 冻结：钱从可用账户移到冻结账户。两条腿必须同时写，
     * 否则 SUM(AVAILABLE) 与 balance 会在下一次对账时对不上。
     */
    @Transactional
    public void freeze(Long userId, BigDecimal amount, Long orderId) {
        freeze(userId, amount, orderId, "冻结至订单");
    }

    /** 带备注的冻结：修改悬赏金额补冻差额时，备注要能解释这笔钱为什么被冻。 */
    @Transactional
    public void freeze(Long userId, BigDecimal amount, Long orderId, String remark) {
        validateAmount(amount);
        Wallet wallet = lock(userId);
        if (wallet.getBalance().compareTo(amount) < 0) {
            throw new BizException("余额不足，无法冻结");
        }
        wallet.setBalance(wallet.getBalance().subtract(amount));
        wallet.setFrozen(wallet.getFrozen().add(amount));
        Wallet saved = walletRepository.save(wallet);
        walletLogRepository.save(WalletLog.entry(userId, "FREEZE", WalletAccount.AVAILABLE, amount.negate(),
                saved.getBalance(), saved.getFrozen(), orderId, null, remark));
        walletLogRepository.save(WalletLog.entry(userId, "FREEZE", WalletAccount.FROZEN, amount,
                saved.getBalance(), saved.getFrozen(), orderId, null, remark));
    }

    @Transactional
    public void unfreeze(Long userId, BigDecimal amount, Long orderId) {
        unfreeze(userId, amount, orderId, "取消解冻退回");
    }

    /** 带备注的解冻：修改悬赏降低金额时，这不是「取消」，而是退回差额。 */
    @Transactional
    public void unfreeze(Long userId, BigDecimal amount, Long orderId, String remark) {
        validateAmount(amount);
        Wallet wallet = lock(userId);
        if (wallet.getFrozen().compareTo(amount) < 0) {
            throw new BizException("冻结金额异常，无法解冻");
        }
        wallet.setFrozen(wallet.getFrozen().subtract(amount));
        wallet.setBalance(wallet.getBalance().add(amount));
        Wallet saved = walletRepository.save(wallet);
        walletLogRepository.save(WalletLog.entry(userId, "UNFREEZE", WalletAccount.FROZEN, amount.negate(),
                saved.getBalance(), saved.getFrozen(), orderId, null, remark));
        walletLogRepository.save(WalletLog.entry(userId, "UNFREEZE", WalletAccount.AVAILABLE, amount,
                saved.getBalance(), saved.getFrozen(), orderId, null, remark));
    }

    /**
     * 全额结算：买家的冻结款放给卖家。
     *
     * <p>S4 只保留"全给 / 全退"的二元通道，按比例拆分在 S5 的裁决单里做。
     * 买家那条腿记在 FROZEN 账户（金额为负），这样冻结余额的减少同样有据可查——
     * 改造前这里记的是 amount=0 的 PAY 流水，财务上等于什么都没说。
     */
    @Transactional
    public void settle(Long buyerId, Long sellerId, BigDecimal amount, Long orderId) {
        validateAmount(amount);
        // Two orders between the same users may settle in opposite directions.
        boolean buyerFirst = buyerId.compareTo(sellerId) < 0;
        Wallet first = lock(buyerFirst ? buyerId : sellerId);
        Wallet second = lock(buyerFirst ? sellerId : buyerId);
        Wallet buyer = buyerFirst ? first : second;
        Wallet seller = buyerFirst ? second : first;
        if (buyer.getFrozen().compareTo(amount) < 0) {
            throw new BizException("冻结金额异常，无法结算");
        }
        buyer.setFrozen(buyer.getFrozen().subtract(amount));
        Wallet savedBuyer = walletRepository.save(buyer);
        walletLogRepository.save(WalletLog.entry(buyerId, "PAY", WalletAccount.FROZEN, amount.negate(),
                savedBuyer.getBalance(), savedBuyer.getFrozen(), orderId, null,
                "订单托管款已结算 ¥" + amount.setScale(2).toPlainString()));

        seller.setBalance(seller.getBalance().add(amount));
        Wallet savedSeller = walletRepository.save(seller);
        walletLogRepository.save(WalletLog.entry(sellerId, "INCOME", WalletAccount.AVAILABLE, amount,
                savedSeller.getBalance(), savedSeller.getFrozen(), orderId, null, "接单收入"));
    }

    /**
     * 按比例结算：买家冻结款拆成"退给买家"和"放给卖家"两条腿。
     *
     * <p>裁决单只能描述比例，真正拆钱在这里。三条腿保证资金守恒：
     * 买家 FROZEN 减少总额，买家 AVAILABLE 增加退款额，卖家 AVAILABLE 增加放款额。
     * refund + release 必须等于订单金额，否则等于凭空造钱或销毁钱。
     */
    @Transactional
    public void settleSplit(Long buyerId, Long sellerId, BigDecimal refund, BigDecimal release, Long orderId) {
        BigDecimal safeRefund = refund == null ? BigDecimal.ZERO : refund;
        BigDecimal safeRelease = release == null ? BigDecimal.ZERO : release;
        if (safeRefund.signum() < 0 || safeRelease.signum() < 0) {
            throw new BizException("裁决金额不能为负数");
        }
        BigDecimal total = safeRefund.add(safeRelease);
        validateAmount(total);

        // 两笔订单可能方向相反，按 id 升序加锁，避免死锁
        boolean buyerFirst = buyerId.compareTo(sellerId) < 0;
        Wallet first = lock(buyerFirst ? buyerId : sellerId);
        Wallet second = lock(buyerFirst ? sellerId : buyerId);
        Wallet buyer = buyerFirst ? first : second;
        Wallet seller = buyerFirst ? second : first;

        if (buyer.getFrozen().compareTo(total) < 0) {
            throw new BizException("冻结金额异常，无法结算");
        }
        buyer.setFrozen(buyer.getFrozen().subtract(total));
        Wallet savedBuyer = walletRepository.save(buyer);
        walletLogRepository.save(WalletLog.entry(buyerId, "PAY", WalletAccount.FROZEN, total.negate(),
                savedBuyer.getBalance(), savedBuyer.getFrozen(), orderId, null,
                "争议结算，托管款拆分 ¥" + total.setScale(2).toPlainString()));

        if (safeRefund.signum() > 0) {
            buyer.setBalance(buyer.getBalance().add(safeRefund));
            savedBuyer = walletRepository.save(buyer);
            walletLogRepository.save(WalletLog.entry(buyerId, "REFUND", WalletAccount.AVAILABLE, safeRefund,
                    savedBuyer.getBalance(), savedBuyer.getFrozen(), orderId, null, "裁决退款"));
        }
        if (safeRelease.signum() > 0) {
            seller.setBalance(seller.getBalance().add(safeRelease));
            Wallet savedSeller = walletRepository.save(seller);
            walletLogRepository.save(WalletLog.entry(sellerId, "INCOME", WalletAccount.AVAILABLE, safeRelease,
                    savedSeller.getBalance(), savedSeller.getFrozen(), orderId, null, "裁决放款"));
        }
    }

    /**
     * 可用余额转移：唯一允许跨人动"可用余额"的原语。
     *
     * <p>追偿、改判差额回滚、售后追索都走这里——各自写一套扣款逻辑，
     * 迟早会出现某一处忘了判余额、把账户扣成负数。
     *
     * <p>返回实际转移额，调用方据此判断是全额还是只扣到余额为止。
     */
    @Transactional
    public BigDecimal moveAvailableUpTo(Long fromUserId, Long toUserId, BigDecimal requested,
                                        Long orderId, String outType, String inType, String remark) {
        if (requested == null || requested.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        if (fromUserId.equals(toUserId)) {
            throw new BizException("收款方与付款方不能是同一账户");
        }
        validateAmount(requested);

        // 按 userId 升序加锁：两笔方向相反的操作不会互相等死
        boolean fromFirst = fromUserId.compareTo(toUserId) < 0;
        Wallet first = lock(fromFirst ? fromUserId : toUserId);
        Wallet second = lock(fromFirst ? toUserId : fromUserId);
        Wallet from = fromFirst ? first : second;
        Wallet to = fromFirst ? second : first;

        BigDecimal actual = requested.min(from.getBalance());
        if (actual.signum() <= 0) {
            return BigDecimal.ZERO;
        }

        from.setBalance(from.getBalance().subtract(actual));
        Wallet savedFrom = walletRepository.save(from);
        walletLogRepository.save(WalletLog.entry(fromUserId, outType, WalletAccount.AVAILABLE,
                actual.negate(), savedFrom.getBalance(), savedFrom.getFrozen(), orderId, null, remark));

        to.setBalance(to.getBalance().add(actual));
        Wallet savedTo = walletRepository.save(to);
        walletLogRepository.save(WalletLog.entry(toUserId, inType, WalletAccount.AVAILABLE,
                actual, savedTo.getBalance(), savedTo.getFrozen(), orderId, null, remark));
        return actual;
    }

    /**
     * 单账户可用余额扣款，用于没有收款方的场景。
     * 扣到余额为止，不产生负数——欠款挂在处罚单上，不靠账户透支表达。
     */
    @Transactional
    public BigDecimal debitAvailableUpTo(Long userId, BigDecimal requested, Long orderId,
                                         String type, String remark) {
        if (requested == null || requested.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        validateAmount(requested);
        Wallet wallet = lock(userId);
        BigDecimal actual = requested.min(wallet.getBalance());
        if (actual.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        wallet.setBalance(wallet.getBalance().subtract(actual));
        Wallet saved = walletRepository.save(wallet);
        walletLogRepository.save(WalletLog.entry(userId, type, WalletAccount.AVAILABLE,
                actual.negate(), saved.getBalance(), saved.getFrozen(), orderId, null, remark));
        return actual;
    }

    public List<WalletLog> logs(Long userId) {
        return walletLogRepository.findByUserIdOrderByIdDesc(userId);
    }

    /**
     * 只读查询：钱包不存在时返回空，<b>绝不</b> {@code getOrCreate}。
     *
     * <p>助手的每次提问都会走这里。如果沿用 getOrCreate，用户问一句「我余额多少」
     * 就会在库里 INSERT 一行钱包——一次只读问答变成一次写操作，
     * 而且是在没有事务的路径上写。
     */
    public Optional<Wallet> findExisting(Long userId) {
        return walletRepository.findByUserId(userId);
    }

    /** 最近若干条可用账户流水，新→旧。limit 夹在 1..20，助手固定传 3 */
    public List<WalletLog> recentAvailableLogs(Long userId, int limit) {
        int safe = Math.max(1, Math.min(20, limit));
        return walletLogRepository.findByUserIdAndAccountOrderByIdDesc(
                userId, WalletAccount.AVAILABLE, PageRequest.of(0, safe));
    }

    private void validateAmount(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0 || amount.stripTrailingZeros().scale() > 2) {
            throw new BizException("金额必须大于 0 且最多两位小数");
        }
        if (amount.compareTo(MAX_SINGLE_AMOUNT) > 0) {
            throw new BizException("单笔金额不能超过 " + MAX_SINGLE_AMOUNT.toPlainString());
        }
    }
}
