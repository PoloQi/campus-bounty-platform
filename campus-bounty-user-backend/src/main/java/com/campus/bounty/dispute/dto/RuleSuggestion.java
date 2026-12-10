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
    /** 命中规则行的子原因 / 影响范围（可能是 ANY），用于管理员核对按哪一档判的 */
    private String subReasonCode;
    private String impactScope;
    private String ruleCode;
    private int ruleVersion;
    private Liability liability;
    private BigDecimal ratio;
    private BigDecimal refundAmount;
    private BigDecimal releaseAmount;
    private String factors;
}
