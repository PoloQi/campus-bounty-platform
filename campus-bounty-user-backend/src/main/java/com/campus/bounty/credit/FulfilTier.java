package com.campus.bounty.credit;

import java.math.BigDecimal;

/**
 * 履约分档位 → 平台内权益。
 *
 * <p>这是 S6 对「学生卖家不交押金，平台靠什么约束他」的回答：
 * 约束力来自<b>接单上限、发布额度、大厅曝光、陪审资格</b>四样，全都不需要谁掏钱，
 * 因此既不构成押金，也不构成罚款（平台对学生没有处罚权，见规划文档 §九）。
 *
 * <p>{@code null} 或没有快照行的人按最高档处理——缺行是迁移覆盖问题，不是劣迹。
 */
public enum FulfilTier {
    /**
     * 最高档仍设上限（800 元），不是放开。
     *
     * <p>下限取「高于小法庭受理上限 500」是刻意的：若最高档只放到 200，
     * 全平台就不可能存在 500 元以上的订单，S5 的「超额案件直接转管理员」会变成
     * 永远走不到的死代码。800 既留住了这条路径，也不等于无上限。
     */
    EXCELLENT(new BigDecimal("10.0"), 5, "800.00", null, true),
    GOOD(new BigDecimal("6.0"), 3, "100.00", null, true),
    LIMITED(new BigDecimal("3.0"), 2, "50.00", null, false),
    SEVERE(BigDecimal.ZERO, 1, "30.00", null, false),
    /** 负分：还能接单，但只准接小额，且不在大厅展示——留一条翻身路径比彻底封死有效 */
    BLOCKED(new BigDecimal("-999"), 1, "20.00", "20.00", false);

    /** 本档下限（含）。缺行按此值处理 */
    private final BigDecimal floor;
    private final int concurrentOrders;
    private final BigDecimal publishCap;
    /** 非空表示本档只允许接不超过该金额的订单 */
    private final BigDecimal maxOrderAmount;
    private final boolean juryAllowed;

    FulfilTier(BigDecimal floor, int concurrentOrders, String publishCap,
               String maxOrderAmount, boolean juryAllowed) {
        this.floor = floor;
        this.concurrentOrders = concurrentOrders;
        this.publishCap = new BigDecimal(publishCap);
        this.maxOrderAmount = maxOrderAmount == null ? null : new BigDecimal(maxOrderAmount);
        this.juryAllowed = juryAllowed;
    }

    /** 从高到低匹配第一个下限不超过当前分的档位 */
    public static FulfilTier of(BigDecimal points) {
        BigDecimal value = points == null ? EXCELLENT.floor : points;
        for (FulfilTier tier : new FulfilTier[]{EXCELLENT, GOOD, LIMITED, SEVERE}) {
            if (value.compareTo(tier.floor) >= 0) {
                return tier;
            }
        }
        return BLOCKED;
    }

    public boolean canAccept(int activeOrders, BigDecimal orderAmount) {
        if (activeOrders >= concurrentOrders) {
            return false;
        }
        return maxOrderAmount == null || orderAmount == null || orderAmount.compareTo(maxOrderAmount) <= 0;
    }

    public boolean canPublish(BigDecimal amount) {
        return amount == null || amount.compareTo(publishCap()) <= 0;
    }

    public BigDecimal publishCap() {
        return publishCap;
    }

    public BigDecimal maxOrderAmount() {
        return maxOrderAmount;
    }

    public int concurrentOrders() {
        return concurrentOrders;
    }

    public boolean juryAllowed() {
        return juryAllowed;
    }

    /** 本档下限。对外只读，供拒绝文案引用——门槛数字只能有档位这一个来源 */
    public BigDecimal floor() {
        return floor;
    }
}
