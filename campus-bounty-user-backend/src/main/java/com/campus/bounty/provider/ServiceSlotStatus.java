package com.campus.bounty.provider;

/**
 * 档期状态。
 *
 * <p>{@link #CLOSED} 同时承担两种语义：「服务者主动关掉这个时段」与「订单释放时该时段已过期」。
 * 两者都不该再被买，也不需要分辨——买家的动作都是「换一个时段」。
 */
public enum ServiceSlotStatus {
    /** 可预约 */
    OPEN,
    /** 已售出，绑在一条订单上 */
    BOOKED,
    /** 服务已完成 */
    COMPLETED,
    /** 已关闭：服务者撤下、服务下架、或订单取消后该时段已过期 */
    CLOSED
}
