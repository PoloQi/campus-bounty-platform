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

    @Column(name = "closed_at")
    private LocalDateTime closedAt;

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
