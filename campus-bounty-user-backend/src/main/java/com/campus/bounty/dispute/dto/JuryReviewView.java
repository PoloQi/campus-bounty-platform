package com.campus.bounty.dispute.dto;

import com.campus.bounty.dispute.PartyRole;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
public class JuryReviewView {
    private Long taskId;
    private Long caseId;
    private String reasonCode;
    private BigDecimal amount;
    private String caseStatus;
    private PartyRole vote;
    private String reason;
    private LocalDateTime votedAt;
    private LocalDateTime expireAt;
    private String rewardStatus;
    private BigDecimal rewardAmount;
}
