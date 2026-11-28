package com.campus.bounty.dispute.dto;

import com.campus.bounty.dispute.PartyRole;
import lombok.Data;

import java.math.BigDecimal;

@Data
public class JuryVoteResult {
    private Long taskId;
    private Long caseId;
    private PartyRole vote;
    private String rewardStatus;
    private BigDecimal rewardAmount;
}
