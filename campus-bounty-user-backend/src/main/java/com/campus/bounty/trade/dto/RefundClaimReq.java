package com.campus.bounty.trade.dto;

import com.campus.bounty.dispute.DamageLevel;
import com.campus.bounty.dispute.ImpactScope;
import com.campus.bounty.dispute.ReasonCode;
import com.campus.bounty.dispute.RemedyType;
import com.campus.bounty.dispute.SubReasonCode;
import com.campus.bounty.trade.RefundClaimScope;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * 买家申请退款 / 售后。
 *
 * <p>{@code scope} 允许留空：进行中的订单只能是退款、已完成的订单只能是售后，
 * 让服务端按订单状态推导，比让前端猜一个再被后端驳回少一次往返。
 * 金额留空表示「全额」——绝大多数协商就是全额退，不该逼用户先算一遍。
 *
 * <p>两类字段并存是刻意的：
 * <ul>
 *   <li>新客户端答「发生了什么（reason + subReason）→ 影响到什么（impact）→ 想怎么解决（remedy）」，
 *       由服务端派生出 {@code damageLevel}，<b>忽略</b>客户端传来的 damageLevel；</li>
 *   <li>旧客户端只传 {@code damageLevel}，仍可创建协商单（兼容路径）。</li>
 * </ul>
 * 两者都为空时服务端直接拒单，而不是替用户编一个档位——档位决定退款比例，编错了钱就退错了。
 *
 * <p>canonical 构造器显式标注 {@code @JsonCreator}：本 record 为了兼容旧构造点保留了
 * 一个五参重载，若不指定，反序列化可能挑错构造器，把新字段静默丢掉。
 */
public record RefundClaimReq(
        RefundClaimScope scope,
        @NotNull(message = "请选择事由") ReasonCode reasonCode,
        DamageLevel damageLevel,
        @DecimalMin(value = "0.01", message = "退款金额必须大于 0") BigDecimal amount,
        @Size(max = 500, message = "事实说明不超过 500 字") String reason,
        SubReasonCode subReasonCode,
        ImpactScope impactScope,
        RemedyType remedyType) {

    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    public RefundClaimReq(
            @JsonProperty("scope") RefundClaimScope scope,
            @JsonProperty("reasonCode") ReasonCode reasonCode,
            @JsonProperty("damageLevel") DamageLevel damageLevel,
            @JsonProperty("amount") BigDecimal amount,
            @JsonProperty("reason") String reason,
            @JsonProperty("subReasonCode") SubReasonCode subReasonCode,
            @JsonProperty("impactScope") ImpactScope impactScope,
            @JsonProperty("remedyType") RemedyType remedyType) {
        this.scope = scope;
        this.reasonCode = reasonCode;
        this.damageLevel = damageLevel;
        this.amount = amount;
        this.reason = reason;
        this.subReasonCode = subReasonCode;
        this.impactScope = impactScope;
        this.remedyType = remedyType;
    }

    /**
     * 旧客户端 / 老测试的构造器：不带结构化字段。
     * 保留它是为了让 8 处既有构造点不必跟着改签名。
     */
    public RefundClaimReq(RefundClaimScope scope, ReasonCode reasonCode, DamageLevel damageLevel,
                          BigDecimal amount, String reason) {
        this(scope, reasonCode, damageLevel, amount, reason, null, null, null);
    }
}
