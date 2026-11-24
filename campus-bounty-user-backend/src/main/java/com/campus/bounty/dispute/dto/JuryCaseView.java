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
    private List<EvidenceView> evidences;
    private PartyRole myVote;
    private String myReason;
    private boolean canVote;
}
