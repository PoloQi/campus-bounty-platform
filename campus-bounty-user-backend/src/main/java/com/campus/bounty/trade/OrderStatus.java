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
    /**
     * 买家已申请退款，双方在协商中。订单暂时离开正常运行态：
     * 卖家不能交付、买家不能确认、自动确认也扫不到它。
     */
    REFUNDING,
    DISPUTED,
    COMPLETED,
    /** 已完成订单进入售后处理中。资金早已放款，售后只动卖家的可用余额 */
    AFTER_SALE,
    /**
     * 退款已执行，接单者正在申诉追回。钱已到买家手上，这里只动买家的可用余额；
     * 与 AFTER_SALE 正好互为镜像，两者都不碰托管。
     */
    RECLAIMING,
    /** 累计退款等于订单金额：钱退完了，订单不再是卖家收入 */
    REFUNDED,
    CANCELLED
}
