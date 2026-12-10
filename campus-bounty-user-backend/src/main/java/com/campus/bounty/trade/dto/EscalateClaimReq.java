package com.campus.bounty.trade.dto;

import com.campus.bounty.dispute.DamageLevel;
import com.campus.bounty.dispute.ImpactScope;
import com.campus.bounty.dispute.ReasonCode;
import com.campus.bounty.dispute.RemedyType;
import com.campus.bounty.dispute.SubReasonCode;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Size;

/**
 * 协商不成 → 申请平台介入。
 *
 * <p>各项全部可选：协商单里已经记了事由、问题类型、影响范围、诉求和事实，升级时默认沿用。
 * 只有当买家在协商之后发现了新情况（比如对方其实一直没交付）才需要改写。
 *
 * <p>注意换主因时的组合：如果请求覆盖了 {@code reasonCode} 却没给 {@code subReasonCode}，
 * 服务端<b>不会</b>继承旧子原因（旧子原因可能根本不属于新主因），而是按新主因取默认叶子；
 * 两者都给时要求 parent 匹配，避免「质量问题 + 迟到叶子」这种自相矛盾的案件。
 */
public record EscalateClaimReq(
        ReasonCode reasonCode,
        DamageLevel damageLevel,
        @Size(max = 500, message = "事实说明不超过 500 字") String reason,
        SubReasonCode subReasonCode,
        ImpactScope impactScope,
        RemedyType remedyType) {

    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    public EscalateClaimReq(
            @JsonProperty("reasonCode") ReasonCode reasonCode,
            @JsonProperty("damageLevel") DamageLevel damageLevel,
            @JsonProperty("reason") String reason,
            @JsonProperty("subReasonCode") SubReasonCode subReasonCode,
            @JsonProperty("impactScope") ImpactScope impactScope,
            @JsonProperty("remedyType") RemedyType remedyType) {
        this.reasonCode = reasonCode;
        this.damageLevel = damageLevel;
        this.reason = reason;
        this.subReasonCode = subReasonCode;
        this.impactScope = impactScope;
        this.remedyType = remedyType;
    }

    /** 旧构造器：只覆盖事由/损害/说明 */
    public EscalateClaimReq(ReasonCode reasonCode, DamageLevel damageLevel, String reason) {
        this(reasonCode, damageLevel, reason, null, null, null);
    }
}
