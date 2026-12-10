package com.campus.bounty.dispute.dto;

import com.campus.bounty.dispute.CaseType;
import com.campus.bounty.dispute.DamageLevel;
import com.campus.bounty.dispute.ImpactScope;
import com.campus.bounty.dispute.ReasonCode;
import com.campus.bounty.dispute.RemedyType;
import com.campus.bounty.dispute.SubReasonCode;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 发起争议。
 *
 * <p>{@code damageLevel} 从「用户必填」降为「可空」：新入口答的是
 * 事由 + 子原因 + 影响范围，由 {@code ClaimImpactResolver} 派生出具体档位；
 * 旧入口/旧客户端只给 damageLevel 也仍然受理。
 *
 * <p>刻意不提供「默认 MODERATE」的兜底：默认值等于替用户编了一个事实，
 * 而损害程度直接决定退款比例与信用扣分，编错了钱就退错了、分也扣错了。
 * 两者都没给时由服务层明确拒绝，并提示用户回去选原因。
 *
 * <p>canonical 构造器显式标注 {@code @JsonCreator}：本 record 保留了四参旧构造器
 * （46 处测试构造点依赖它），不指定的话 Jackson 可能挑错构造器，把子原因/影响范围丢掉。
 */
public record OpenDisputeReq(
        CaseType caseType,
        @NotNull(message = "请选择争议事由") ReasonCode reasonCode,
        DamageLevel damageLevel,
        @NotBlank(message = "请说明争议事实") @Size(max = 500, message = "争议说明不超过 500 字") String reason,
        SubReasonCode subReasonCode,
        ImpactScope impactScope,
        RemedyType remedyType) {

    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    public OpenDisputeReq(
            @JsonProperty("caseType") CaseType caseType,
            @JsonProperty("reasonCode") ReasonCode reasonCode,
            @JsonProperty("damageLevel") DamageLevel damageLevel,
            @JsonProperty("reason") String reason,
            @JsonProperty("subReasonCode") SubReasonCode subReasonCode,
            @JsonProperty("impactScope") ImpactScope impactScope,
            @JsonProperty("remedyType") RemedyType remedyType) {
        this.caseType = caseType;
        this.reasonCode = reasonCode;
        this.damageLevel = damageLevel;
        this.reason = reason;
        this.subReasonCode = subReasonCode;
        this.impactScope = impactScope;
        this.remedyType = remedyType;
    }

    /** 旧构造器：S5 起的老写法（事由 × 损害程度 × 事实） */
    public OpenDisputeReq(CaseType caseType, ReasonCode reasonCode, DamageLevel damageLevel, String reason) {
        this(caseType, reasonCode, damageLevel, reason, null, null, null);
    }
}
