package com.campus.bounty.wallet;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Enumerated;
import jakarta.persistence.EnumType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "wallet_log")
@Getter
@Setter
public class WalletLog {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false, length = 16)
    private String type;

    /**
     * 这条流水影响的是哪个账户。历史数据在迁移时统一填 AVAILABLE。
     */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private WalletAccount account = WalletAccount.AVAILABLE;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal amount;

    @Column(name = "balance_after", nullable = false, precision = 30, scale = 2)
    private BigDecimal balanceAfter;

    /**
     * 本条流水发生后的冻结余额快照。历史行（S4 之前）为 null，不伪造。
     */
    @Column(name = "frozen_after", precision = 30, scale = 2)
    private BigDecimal frozenAfter;

    @Column(name = "order_id")
    private Long orderId;

    /**
     * 充值入账对应的支付单。对账时用它把"余额为什么涨了"追到具体单据上。
     */
    @Column(name = "payment_order_id")
    private Long paymentOrderId;

    @Column(length = 100)
    private String remark;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    /**
     * 旧签名保留：历史调用方只关心可用余额，account 默认 AVAILABLE、不写冻结快照。
     */
    public static WalletLog of(Long userId, String type, BigDecimal amount, BigDecimal balanceAfter,
                               Long orderId, String remark) {
        return entry(userId, type, WalletAccount.AVAILABLE, amount, balanceAfter, null, orderId, null, remark);
    }

    public static WalletLog entry(Long userId, String type, WalletAccount account, BigDecimal amount,
                                  BigDecimal balanceAfter, BigDecimal frozenAfter, Long orderId,
                                  Long paymentOrderId, String remark) {
        WalletLog log = new WalletLog();
        log.userId = userId;
        log.type = type;
        log.account = account == null ? WalletAccount.AVAILABLE : account;
        log.amount = amount;
        log.balanceAfter = balanceAfter;
        log.frozenAfter = frozenAfter;
        log.orderId = orderId;
        log.paymentOrderId = paymentOrderId;
        log.remark = remark;
        return log;
    }
}
