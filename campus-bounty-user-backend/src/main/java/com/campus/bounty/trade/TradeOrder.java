package com.campus.bounty.trade;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "trade_order", uniqueConstraints = @UniqueConstraint(
        name = "uk_trade_order_purchase_request", columnNames = {"post_id", "buyer_id", "purchase_request_id"}))
@Getter
@Setter
public class TradeOrder {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "post_id", nullable = false)
    private Long postId;

    @Column(name = "buyer_id", nullable = false)
    private Long buyerId;

    @Column(name = "seller_id")
    private Long sellerId;

    @JsonIgnore
    @Column(name = "purchase_request_id", length = 36, updatable = false)
    private String purchaseRequestId;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private OrderStatus status = OrderStatus.PENDING;

    /** 买家确认（或系统自动确认）完成的时间，同时是售后窗口的起算点 */
    @Column(name = "confirmed_at")
    private LocalDateTime confirmedAt;

    /** 售后追索截止时间，S4 只落列不启用，S5 的 AFTER_SALE 从这里判断 */
    @Column(name = "after_sale_deadline")
    private LocalDateTime afterSaleDeadline;

    /** 取消发起方：BUYER / SELLER / ADMIN / SYSTEM */
    @Column(name = "cancel_by", length = 16)
    private String cancelBy;

    @Column(name = "cancel_reason", length = 200)
    private String cancelReason;

    /** 违约金，从买家冻结款中扣下并放给守约方 */
    @Column(name = "cancel_penalty", nullable = false, precision = 30, scale = 2)
    private BigDecimal cancelPenalty = BigDecimal.ZERO;

    @Column(name = "cancelled_at")
    private LocalDateTime cancelledAt;

    /**
     * 售后累计实际退款。与 amount 分开记：订单金额是事实，退了多少是另一个事实，
     * 用「金额 - 已退」推断终态迟早算错。
     */
    @Column(name = "refunded_amount", nullable = false, precision = 30, scale = 2)
    private BigDecimal refundedAmount = BigDecimal.ZERO;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();
}
