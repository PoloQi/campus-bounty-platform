package com.campus.bounty.wallet;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Enumerated;
import jakarta.persistence.EnumType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 充值支付单。
 *
 * <p>没有这张表之前，{@code POST /api/wallet/recharge} 是"点一下就涨余额"——
 * 事后既回答不了"这笔钱从哪来"，也无法防止同一笔回调被打两次。
 * 有了单据之后，余额增长的每一分钱都必须能追到一张 PAID 状态的支付单。
 */
@Entity
@Table(name = "t_payment_order", uniqueConstraints = {
        @UniqueConstraint(name = "uk_payment_order_no", columnNames = "order_no"),
        @UniqueConstraint(name = "uk_payment_idem", columnNames = {"user_id", "idempotency_key"}),
        @UniqueConstraint(name = "uk_payment_txn", columnNames = {"channel", "channel_txn_id"})
})
@Getter
@Setter
public class PaymentOrder {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "order_no", nullable = false, length = 32)
    private String orderNo;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false, precision = 30, scale = 2)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private PaymentChannel channel = PaymentChannel.MOCK;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private PaymentStatus status = PaymentStatus.CREATED;

    /** 渠道流水号，回调幂等的第二道保险（第一道是状态机）。 */
    @Column(name = "channel_txn_id", length = 64)
    private String channelTxnId;

    @Column(name = "idempotency_key", nullable = false, length = 36)
    private String idempotencyKey;

    @Column(name = "expire_at")
    private LocalDateTime expireAt;

    @Column(name = "paid_at")
    private LocalDateTime paidAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();
}
