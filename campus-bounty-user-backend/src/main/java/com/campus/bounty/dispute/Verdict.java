package com.campus.bounty.dispute;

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
 * 裁决单：只描述"谁得多少钱"，不碰资金。
 * 执行由独立服务做，且必须校验复核人 ≠ 裁决人——裁判员不能自己出纳。
 */
@Entity
@Table(name = "t_verdict")
@Getter
@Setter
public class Verdict {
    /** 系统自动复核（小法庭计票达标）用的固定复核人，避免"自己复核自己" */
    public static final Long SYSTEM_REVIEWER = 0L;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "case_id", nullable = false)
    private Long caseId;

    @Column(name = "order_id", nullable = false)
    private Long orderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private VerdictSource source;

    @Column(name = "release_amount", nullable = false, precision = 30, scale = 2)
    private BigDecimal releaseAmount = BigDecimal.ZERO;

    @Column(name = "refund_amount", nullable = false, precision = 30, scale = 2)
    private BigDecimal refundAmount = BigDecimal.ZERO;

    @Enumerated(EnumType.STRING)
    @Column(name = "reason_code", nullable = false, length = 24)
    private ReasonCode reasonCode;

    @Column(nullable = false, length = 500)
    private String comment;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private VerdictStatus status = VerdictStatus.PENDING;

    @Column(name = "created_by")
    private Long createdBy;

    @Column(name = "reviewed_by")
    private Long reviewedBy;

    @Column(name = "reject_reason", length = 500)
    private String rejectReason;

    @Column(name = "executed_at")
    private LocalDateTime executedAt;

    // ---- S5 判责维度（列由 2026-11-22-s5-liability.sql §2.2 建立）----

    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private Liability liability;

    @Enumerated(EnumType.STRING)
    @Column(name = "damage_level", length = 16)
    private DamageLevel damageLevel;

    /** 退款比例，refund = order.amount × ratio；手工裁决未填比例时为空 */
    @Column(precision = 5, scale = 2)
    private BigDecimal ratio;

    /** 依据的规则与版本；管理员手改金额时保留原规则，事后能看出偏离了哪条口径 */
    @Column(name = "rule_code", length = 32)
    private String ruleCode;

    @Column(name = "rule_version")
    private Integer ruleVersion;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}
