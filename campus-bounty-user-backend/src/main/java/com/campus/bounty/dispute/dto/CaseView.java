package com.campus.bounty.dispute.dto;

import com.campus.bounty.dispute.DamageLevel;
import com.campus.bounty.dispute.ImpactScope;
import com.campus.bounty.dispute.Liability;
import com.campus.bounty.dispute.PartyRole;
import com.campus.bounty.dispute.RemedyType;
import com.campus.bounty.dispute.SubReasonCode;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 案件视图。这是"盲审"真正落地的地方：整个对象里没有任何用户 id、昵称、头像，
 * 双方一律显示为"买家 A / 卖家 B"。管理员和陪审员看到的都是这一份，
 * 想偏袒熟人也得先违规去别的接口查身份，而查身份是有日志的。
 */
@Data
public class CaseView {
    private Long id;
    private Long orderId;
    private String caseType;
    private String stage;
    private String status;
    private String reasonCode;
    private String reason;
    private BigDecimal amount;
    /** 已退给买家的金额。申诉（RECLAIM）只裁这笔钱，裁决表单要用它做校验 */
    private BigDecimal refundedAmount;

    /** 当前查看者的角色；非参与方为 null */
    private PartyRole myRole;
    private boolean participant;
    /** 当前查看者是否可以提交证据（举证期，或仲裁进行中的补充一轮） */
    private boolean canSubmitEvidence;
    /** 首发一轮只在举证期开放；开审后首发按钮必须收起来 */
    private boolean canSubmitFirstRound;
    /** 每方一次的补充举证是否还有额度 */
    private boolean canSubmitSupplement;
    /** 双方首轮材料是否齐——齐了才进 48 小时仲裁计时 */
    private boolean firstRoundReady;
    private boolean myFirstRoundSubmitted;
    private boolean counterpartFirstRoundSubmitted;

    private String buyerLabel;
    private String sellerLabel;
    private PartyRole appellantParty;

    private LocalDateTime respondDeadline;
    private LocalDateTime voteDeadline;
    private LocalDateTime createdAt;
    private LocalDateTime closedAt;

    private List<EvidenceView> evidences;

    // ---- S5 判责与时限 ----

    /** 责任归属与损害程度：发起时是声明，裁决后是结论 */
    private Liability liability;
    private DamageLevel damageLevel;
    /**
     * 原因树的三个事实字段。旧案件为空（当时没有这三列），
     * 展示时退回 {@code reasonCode + damageLevel}，不要当成「用户没填」。
     */
    private SubReasonCode subReasonCode;
    private ImpactScope impactScope;
    private RemedyType remedyType;
    private String ruleCode;
    private Integer ruleVersion;
    private String liabilityNote;

    /** 被诉方是否逾期未答辩（视为放弃抗辩），逾期不影响出裁决，但会写进理由 */
    private boolean lateRespond;

    /** 复核申请截止，配合 serverNow 做前端倒计时，避免用户机器时钟不准 */
    private LocalDateTime appealDeadline;
    private LocalDateTime serverNow;

    /** 以下两项只在结案后填充：投票期间任何计票都不可见 */
    private String verdictSummary;
    private String voteSummary;
}
