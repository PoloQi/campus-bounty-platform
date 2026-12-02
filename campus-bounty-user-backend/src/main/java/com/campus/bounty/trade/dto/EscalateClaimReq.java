package com.campus.bounty.trade.dto;

import com.campus.bounty.dispute.DamageLevel;
import com.campus.bounty.dispute.ReasonCode;
import jakarta.validation.constraints.Size;

/**
 * 协商不成 → 申请平台介入。
 *
 * <p>三项全部可选：协商单里已经记了事由、损害程度和事实，升级时默认沿用。
 * 只有当买家在协商之后发现了新情况（比如对方其实一直没交付）才需要改写。
 */
public record EscalateClaimReq(
        ReasonCode reasonCode,
        DamageLevel damageLevel,
        @Size(max = 500, message = "事实说明不超过 500 字") String reason) {
}
