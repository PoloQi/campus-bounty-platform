package com.campus.bounty.trade;

import com.campus.bounty.dispute.DamageLevel;
import com.campus.bounty.dispute.ImpactScope;
import com.campus.bounty.dispute.ReasonCode;
import com.campus.bounty.dispute.RemedyType;
import com.campus.bounty.dispute.SubReasonCode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 退款 / 售后协商单：买家不满意的第一站。
 *
 * <p>它<b>不是</b>争议案件的前置记录表，而是一个独立的、有独立结局的单据：
 * 大部分协商会在这里结掉（同意退款、买家自己想通撤回），只有谈崩的那部分才往后走。
 * 把协商塞进案件表会把「一张正在谈的单」渲染成「一桩已经立案的纠纷」，
 * 双方一进页面就看到举证倒计时，那不叫协商。
 *
 * <p>{@code fromStatus} 只在 {@link RefundClaimScope#ONGOING} 有意义：
 * 协商期间订单离开正常状态（{@code REFUNDING}），拒绝、超时、撤回都要按它原路退回。
 */
@Entity
@Table(name = "t_refund_claim")
@Getter
@Setter
public class RefundClaim {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "order_id", nullable = false)
    private Long orderId;

    /** 申请人，恒为买家：能要求退钱的只有付钱的一方 */
    @Column(name = "buyer_id", nullable = false)
    private Long buyerId;

    /** 被申请人，恒为接单者 */
    @Column(name = "seller_id", nullable = false)
    private Long sellerId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private RefundClaimScope scope = RefundClaimScope.ONGOING;

    @Enumerated(EnumType.STRING)
    @Column(name = "reason_code", nullable = false, length = 24)
    private ReasonCode reasonCode;

    /**
     * 损害程度沿用判责刻度：协商失败要转案件时，它是查判责表的输入，不用再问一遍。
     *
     * <p>Phase 1 起它<b>不再由用户自选</b>，而是 {@code ClaimImpactResolver} 按
     * 子原因 + 影响范围派生出来的兼容档位。旧客户端仍可直接提交它（兼容路径）。
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "damage_level", nullable = false, length = 16)
    private DamageLevel damageLevel;

    /** 场景化二级原因（原因树叶子）：用户答「发生了什么」。NULL 表示旧口径，旧客户端不会传 */
    @Enumerated(EnumType.STRING)
    @Column(name = "sub_reason_code", length = 32)
    private SubReasonCode subReasonCode;

    /** 客观影响范围：用户在「影响到什么」这一步选的。NULL 表示旧口径 */
    @Enumerated(EnumType.STRING)
    @Column(name = "impact_scope", length = 24)
    private ImpactScope impactScope;

    /** 诉求：全额 / 部分退款。NULL 表示旧口径（当时没有这个字段） */
    @Enumerated(EnumType.STRING)
    @Column(name = "remedy_type", length = 24)
    private RemedyType remedyType;

    @Column(nullable = false, length = 500)
    private String reason;

    /** 申请退款金额。售后场景下可能小于剩余可退额，允许部分退 */
    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private RefundClaimStatus status = RefundClaimStatus.PENDING;

    /** 接单者的答复说明。拒绝时必须写，同意时可留空 */
    @Column(name = "seller_reply", length = 200)
    private String sellerReply;

    @Column(name = "replied_at")
    private LocalDateTime repliedAt;

    /** 答复时限。过了这个点系统直接退款——接单者的沉默不能让买家的钱一直冻着 */
    @Column(name = "respond_deadline", nullable = false)
    private LocalDateTime respondDeadline;

    /** 实际退出去的钱。卖家余额不足时可能小于申请额，差额只能走处罚单挂账 */
    @Column(name = "refunded_amount", nullable = false, precision = 30, scale = 2)
    private BigDecimal refundedAmount = BigDecimal.ZERO;

    /** 协商开始前订单的状态，仅 ONGOING 使用 */
    @Column(name = "from_status", length = 16)
    private String fromStatus;

    /** 升级后生成的案件 id，便于从协商单直接跳到案件 */
    @Column(name = "escalated_case_id")
    private Long escalatedCaseId;

    /**
     * 超时未答复。它不是判负，也不进信用账本——只是把「这笔钱为什么被退回去」写清楚，
     * 卖家事后回来查得出是自己错过了答复期，而不是系统乱动他的钱。
     */
    @Column(name = "late_respond", nullable = false, columnDefinition = "tinyint")
    private boolean lateRespond;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();

    @Column(name = "closed_at")
    private LocalDateTime closedAt;

    public boolean isPending() {
        return status == RefundClaimStatus.PENDING;
    }

    /** 谈崩了：只有对方明确拒绝才需要买家去申请平台介入 */
    public boolean isNegotiationFailed() {
        return status == RefundClaimStatus.REJECTED;
    }

    /**
     * 自动退款只退到卖家余额为止，售后场景可能不够。
     * 差额没人补，买家得能就这部分继续找平台——否则欠的钱只有账本记得。
     */
    public boolean hasUnrefundedShortfall() {
        return status == RefundClaimStatus.AUTO_REFUNDED
                && (refundedAmount == null || refundedAmount.compareTo(amount) < 0);
    }
}
