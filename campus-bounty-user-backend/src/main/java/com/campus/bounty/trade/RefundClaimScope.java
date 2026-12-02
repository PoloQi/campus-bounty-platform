package com.campus.bounty.trade;

/**
 * 协商单管的是哪一段交易。
 *
 * <p>两段的钱不在同一个口袋，所以必须分开记：{@code ONGOING} 的托管款还冻在买家账上，
 * 协商一致是「解冻或拆分」；{@code AFTER_SALE} 的钱早就放给卖家了，
 * 只能从卖家的可用余额里扣回来。混成一类迟早会把 frozen 改成负数。
 */
public enum RefundClaimScope {
    /** 进行中 / 待确认：钱在托管里 */
    ONGOING,
    /** 已完成 7 天窗口内：钱在卖家余额里 */
    AFTER_SALE
}
