package com.campus.bounty.dispute.dto;

import lombok.Data;

import java.math.BigDecimal;

@Data
public class JuryEligibilityView {
    private boolean eligible;
    private String message;
    private BigDecimal rewardAmount;
    private BigDecimal dailyRewardCap;
    private BigDecimal todayRewardAmount;
    private BigDecimal remainingRewardAmount;
}
