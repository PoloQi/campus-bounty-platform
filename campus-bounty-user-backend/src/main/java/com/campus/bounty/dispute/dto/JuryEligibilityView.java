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
    /** 算分值。不足最小样本量时仍返回，供本人理解「为什么我够/不够格」 */
    private BigDecimal reputeScore;
    private BigDecimal fulfilPoints;
    /** 对外是否展示分数（有效评价是否够最小样本量） */
    private boolean showScore;
}
