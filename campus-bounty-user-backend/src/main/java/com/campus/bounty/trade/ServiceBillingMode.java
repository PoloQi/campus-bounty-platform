package com.campus.bounty.trade;

/** 技能服务的成交方式。悬赏不使用该字段，保持 null。 */
public enum ServiceBillingMode {
    /** 一口价直购：无需选择档期，下单后直接进入进行中 */
    DIRECT,
    /** 预约固定价：选择档期，订单金额为服务标价 */
    FIXED_SLOT,
    /** 预约按时长计价：服务标价为每小时单价，订单按档期时长计算 */
    HOURLY_SLOT,
    /**
     * 按件计价：服务标价为每件单价，订单金额为「单价 × 件数」，买家下单时填件数。
     *
     * <p>代取快递、代拿外卖这类活儿的计量单位是「件」，不是「次」也不是「小时」：
     * 一次帮三个人带饭和一次只带一份，投入完全不同，按次收费只能取最大值或最小值，
     * 两边都有人吃亏。它的交付期限与直购同口径——没有可约时段，从下单时刻起算。
     */
    PER_ITEM;

    /**
     * 帖子的成交方式。{@code null} 一律按预约固定价处理：
     * 存量数据、老客户端与悬赏都不会写这个字段，缺省必须是最保守的既有行为。
     */
    public static ServiceBillingMode of(TradePost post) {
        return post == null || post.getBillingMode() == null ? FIXED_SLOT : post.getBillingMode();
    }

    /**
     * 这种卖法要不要排档期。
     *
     * <p>集中在枚举里判断，而不是让各处写 {@code mode != DIRECT}：
     * 每新增一种「不排档期」的卖法（按件就是这样），散落的条件必然漏掉一两处，
     * 于是服务者中心仍然弹出档期表单、买家页仍显示「暂无档期」。
     */
    public boolean usesSlots() {
        return this == FIXED_SLOT || this == HOURLY_SLOT;
    }
}
