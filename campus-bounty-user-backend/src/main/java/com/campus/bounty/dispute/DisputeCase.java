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
 * 争议案件。一次纠纷从受理到结案的全过程都落在这里，
 * 包括谁在什么时候承办、双方各用过几次否决权、裁决单是哪一张。
 */
@Entity
@Table(name = "t_dispute_case")
@Getter
@Setter
public class DisputeCase {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "order_id", nullable = false)
    private Long orderId;

    @Enumerated(EnumType.STRING)
    @Column(name = "case_type", nullable = false, length = 16)
    private CaseType caseType = CaseType.APPEAL;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private CaseStage stage = CaseStage.L2;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private CaseStatus status = CaseStatus.OPEN;

    /** 争议发生时订单的状态，撤回时按它回滚 */
    @Column(name = "from_status", nullable = false, length = 16)
    private String fromStatus;

    @Column(name = "appellant_id", nullable = false)
    private Long appellantId;

    @Column(name = "respondent_id")
    private Long respondentId;

    @Enumerated(EnumType.STRING)
    @Column(name = "appellant_role", nullable = false, length = 8)
    private PartyRole appellantRole;

    @Enumerated(EnumType.STRING)
    @Column(name = "reason_code", nullable = false, length = 24)
    private ReasonCode reasonCode;

    @Column(nullable = false, length = 500)
    private String reason;

    @Column(name = "assignee_id")
    private Long assigneeId;

    @Column(name = "buyer_challenge_used", nullable = false, columnDefinition = "tinyint")
    private boolean buyerChallengeUsed;

    @Column(name = "seller_challenge_used", nullable = false, columnDefinition = "tinyint")
    private boolean sellerChallengeUsed;

    @Column(name = "proposal_refund", precision = 30, scale = 2)
    private BigDecimal proposalRefund;

    @Column(name = "proposal_by")
    private Long proposalBy;

    @Column(name = "proposal_expire_at")
    private LocalDateTime proposalExpireAt;

    @Column(name = "legacy_appeal_id")
    private Long legacyAppealId;

    /**
     * 由哪张退款/售后协商单升级而来。为空表示当事人（通常是卖家）直接立案，
     * 没有经过协商；有值时案件时间线要把协商经过摆出来——陪审员需要知道
     * 「买家先要过钱、卖家怎么回的」，否则只能看到双方各写一段自述。
     */
    @Column(name = "refund_claim_id")
    private Long refundClaimId;

    @Column(name = "legacy_outcome", length = 24)
    private String legacyOutcome;

    @Column(name = "legacy_admin_id")
    private Long legacyAdminId;

    @Column(name = "verdict_id")
    private Long verdictId;

    @Column(name = "respond_deadline")
    private LocalDateTime respondDeadline;

    @Column(name = "vote_deadline")
    private LocalDateTime voteDeadline;

    /**
     * 投票窗口起点。轮次（+24h / +36h）只能靠它算出来——
     * 用 voteDeadline 反推会在窗口长度调整后把所有在途案件一起算错。
     */
    @Column(name = "voting_started_at")
    private LocalDateTime votingStartedAt;

    /** 已发出的邀请轮次：0 未发、1 首轮、2 次轮。必须落库，否则调度器重启会重复邀请 */
    @Column(name = "jury_round", nullable = false, columnDefinition = "tinyint")
    private int juryRound;

    @Column(name = "closed_at")
    private LocalDateTime closedAt;

    // ---- S5 判责维度（列由 2026-11-22-s5-liability.sql §2.1 建立）----

    /** 责任归属，裁决落定后与裁决单保持一致，便于不查子表就能看结论 */
    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private Liability liability;

    /** 发起争议时声明的损害程度，是判责的输入，不是结论 */
    @Enumerated(EnumType.STRING)
    @Column(name = "damage_level", length = 16)
    private DamageLevel damageLevel;

    /** 场景化二级原因：从协商单继承，或卖家直接立案时请求里给的值。NULL 表示旧案件 */
    @Enumerated(EnumType.STRING)
    @Column(name = "sub_reason_code", length = 32)
    private SubReasonCode subReasonCode;

    /** 客观影响范围。NULL 表示旧案件（清单代） */
    @Enumerated(EnumType.STRING)
    @Column(name = "impact_scope", length = 24)
    private ImpactScope impactScope;

    /** 申请人诉请的解决方式。NULL 表示旧案件 */
    @Enumerated(EnumType.STRING)
    @Column(name = "remedy_type", length = 24)
    private RemedyType remedyType;

    /** 命中的规则与版本：合起来才能复现「当时按什么比例判的」 */
    @Column(name = "rule_code", length = 32)
    private String ruleCode;

    @Column(name = "rule_version")
    private Integer ruleVersion;

    /** 判责理由摘要，进案件时间线给双方看 */
    @Column(name = "liability_note", length = 300)
    private String liabilityNote;

    /** 复核申请截止，裁决生效 + 7 天（Task 8 填充） */
    @Column(name = "appeal_deadline")
    private LocalDateTime appealDeadline;

    /** 被诉方逾期未答辩，视为放弃抗辩；由定时扫描打标，不靠人记 */
    @Column(name = "late_respond", nullable = false, columnDefinition = "tinyint")
    private boolean lateRespond;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    public boolean isParticipant(Long userId) {
        return userId.equals(appellantId) || userId.equals(respondentId);
    }

    public PartyRole roleOf(Long userId) {
        return userId.equals(appellantId) ? appellantRole
                : (appellantRole == PartyRole.BUYER ? PartyRole.SELLER : PartyRole.BUYER);
    }

    /** 还在程序中的状态。ESCALATED 也算——它只是换了审理层级，案子没结 */
    public boolean isActive() {
        return status == CaseStatus.OPEN || status == CaseStatus.EVIDENCE
                || status == CaseStatus.VOTING || status == CaseStatus.VERDICT
                || status == CaseStatus.ESCALATED;
    }
}
