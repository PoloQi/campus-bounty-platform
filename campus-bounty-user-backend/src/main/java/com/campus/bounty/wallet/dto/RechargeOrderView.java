package com.campus.bounty.wallet.dto;

import com.campus.bounty.wallet.PaymentOrder;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 充值单对外的视图。不直接返回实体，避免把 userId 这类内部字段带出去。
 */
public record RechargeOrderView(
        String orderNo,
        BigDecimal amount,
        String channel,
        String status,
        String channelTxnId,
        LocalDateTime expireAt,
        LocalDateTime paidAt,
        LocalDateTime createdAt
) {
    public static RechargeOrderView of(PaymentOrder order) {
        return new RechargeOrderView(
                order.getOrderNo(),
                order.getAmount(),
                order.getChannel().name(),
                order.getStatus().name(),
                order.getChannelTxnId(),
                order.getExpireAt(),
                order.getPaidAt(),
                order.getCreatedAt());
    }
}
