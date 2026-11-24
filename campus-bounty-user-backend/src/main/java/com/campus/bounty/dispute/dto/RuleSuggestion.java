package com.campus.bounty.dispute.dto;

import com.campus.bounty.dispute.DamageLevel;
import com.campus.bounty.dispute.Liability;
import com.campus.bounty.dispute.ReasonCode;
import com.campus.bounty.dispute.RuleParty;
import lombok.Data;

import java.math.BigDecimal;

/** 判责建议：只读推导结果，不落库，也不动钱。 */
@Data
public class RuleSuggestion {
    private Long caseId;
    private ReasonCode reasonCode;
    private DamageLevel damageLevel;
    private RuleParty partyRole;
    private String ruleCode;
    private int ruleVersion;
    private Liability liability;
    private BigDecimal ratio;
    private BigDecimal refundAmount;
    private BigDecimal releaseAmount;
    private String factors;
}
