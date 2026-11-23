package com.campus.bounty.trade;

/**
 * 订单状态。
 *
 * <p>S4 起 DISPUTED 由「争议案件」与「旧申诉」两条链路共同写入，两者互斥：
 * 同一订单不会同时存在活跃案件与传统申诉（见 DisputeCaseService#open）。
 */
public enum OrderStatus {
    PENDING,
    IN_PROGRESS,
    CONFIRMING,
    DISPUTED,
    COMPLETED,
    CANCELLED
}
