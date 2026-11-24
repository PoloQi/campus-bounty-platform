package com.campus.bounty.dispute.dto;

import com.campus.bounty.dispute.Liability;

import java.math.BigDecimal;

/**
 * 管理端调规则。只允许改这三样：比例、责任归属、是否启用。
 *
 * <p>rule_code / reason_code / damage_level / party_role 是规则的身份，不在可改范围——
 * 改身份等于换了一条规则，历史裁决的引用会瞬间指向别处。要换口径就调比例，
 * 要换身份就新增一条。
 *
 * <p>note 必填：不留理由的比例调整，事后无法判断是纠错还是顺手改的。
 */
public record RuleUpdateReq(
        BigDecimal defaultRatio,
        Liability defaultLiability,
        Boolean enabled,
        String note) {
}
