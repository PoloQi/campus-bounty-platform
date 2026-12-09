package com.campus.bounty.dispute.dto;

import com.campus.bounty.dispute.PartyRole;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** 自愿参评专用脱敏视图，不包含订单或用户标识，也不包含他人投票。 */
@Data
public class JuryCaseView {
    private Long caseId;
    private String caseStatus;
    private String reasonCode;
    private String reason;
    private BigDecimal amount;
    private String buyerLabel;
    private String sellerLabel;
    private LocalDateTime voteDeadline;
    /** 投票窗口起点 T0，前端用它说明「已进入第几轮」 */
    private LocalDateTime votingStartedAt;
    /** 已发出的邀请轮次：0 未发、1 首轮、2 次轮 */
    private int inviteRound;
    /** 当前仍待回应的邀请人数，用于「已邀请 N 位评审」 */
    private int inviteeCount;
    /** 预计结案时间，与 voteDeadline 同值，单独给出是为了让文案不必知道内部口径 */
    private LocalDateTime expectedCloseAt;
    private List<EvidenceView> evidences;
    private PartyRole myVote;
    private String myReason;
    private boolean canVote;
    /**
     * 不能投票的原因；null 表示「能投」。
     *
     * <p>大厅要把它逐条摆出来：同一个案子对甲是「可以评审」，对乙是「完成 3 单后才可投票」，
     * 这一列让「看得见但投不了」变成一句能读懂的话，而不是一块点不动的按钮。
     */
    private String voteBlockReason;
}
