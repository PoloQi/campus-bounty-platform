package com.campus.bounty.dispute;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 处罚事件。两种性质共用一张表，因为它们在时间线上是同一件事的两面：
 * 信用扣分（{@code CREDIT_DEDUCT}，不动钱）与追偿（{@code COMPENSATE}，要动钱）。
 *
 * <p>「应还多少」和「已还多少」必须分开存。合成一个字段，余额不足分次追偿时就再也
 * 说不清这个人到底还欠不欠、欠多少。
 */
@Entity
@Table(name = "t_penalty")
@Getter
@Setter
public class Penalty {
    public static final String TYPE_CREDIT_DEDUCT = "CREDIT_DEDUCT";
    public static final String TYPE_COMPENSATE = "COMPENSATE";

    public static final String RECOVER_NONE = "NONE";
    public static final String RECOVER_PENDING = "PENDING";
    public static final String RECOVER_PARTIAL = "PARTIAL";
    public static final String RECOVER_DONE = "DONE";
    public static final String RECOVER_WAIVED = "WAIVED";

    public static final String STATUS_APPLIED = "APPLIED";
    public static final String STATUS_REVOKED = "REVOKED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "case_id")
    private Long caseId;

    @Column(name = "order_id")
    private Long orderId;

    @Column(name = "verdict_id")
    private Long verdictId;

    @Column(nullable = false, length = 24)
    private String type;

    @Column(nullable = false, length = 16)
    private String source = "VERDICT";

    /** 信用变动，负数表示扣分。S6 的信用分体系消费这一列 */
    @Column(name = "credit_delta", precision = 4, scale = 2)
    private BigDecimal creditDelta;

    /** 应追偿金额。与 wallet 精度对齐，避免 10,2 存的欠款和 30,2 的余额对不上 */
    @Column(precision = 30, scale = 2)
    private BigDecimal amount;

    @Column(name = "recovered_amount", nullable = false, precision = 30, scale = 2)
    private BigDecimal recoveredAmount = BigDecimal.ZERO;

    @Column(name = "recover_status", nullable = false, length = 16)
    private String recoverStatus = RECOVER_NONE;

    @Column(nullable = false, length = 16)
    private String status = STATUS_APPLIED;

    @Column(length = 300)
    private String note;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();

    /** 还欠多少。已结清时返回 0，不再让调用方自己减 */
    public BigDecimal remaining() {
        if (amount == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal paid = recoveredAmount == null ? BigDecimal.ZERO : recoveredAmount;
        return amount.subtract(paid).max(BigDecimal.ZERO);
    }
}
