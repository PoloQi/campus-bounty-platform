package com.campus.bounty.trade.dto;

import com.campus.bounty.dispute.DamageLevel;
import com.campus.bounty.dispute.ReasonCode;
import com.campus.bounty.trade.RefundClaimScope;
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
 */
public record RefundClaimReq(
        RefundClaimScope scope,
        @NotNull(message = "请选择事由") ReasonCode reasonCode,
        @NotNull(message = "请选择损害程度") DamageLevel damageLevel,
        @DecimalMin(value = "0.01", message = "退款金额必须大于 0") BigDecimal amount,
        @Size(max = 500, message = "事实说明不超过 500 字") String reason) {
}
