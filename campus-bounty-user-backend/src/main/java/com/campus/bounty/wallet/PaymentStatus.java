package com.campus.bounty.wallet;

/**
 * 支付单状态。只允许 CREATED -> PAID / CLOSED / FAILED，PAID 是终态。
 */
public enum PaymentStatus {
    /** 已创建，等待支付回调 */
    CREATED,
    /** 已支付，余额已入账 */
    PAID,
    /** 超时关单 */
    CLOSED,
    /** 渠道返回失败 */
    FAILED
}
