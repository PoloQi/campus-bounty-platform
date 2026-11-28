package com.campus.bounty.credit;

/**
 * 卖家接单统计的投影行，由 TradeOrderRepository 的分组查询直接构造。
 *
 * <p>用 Long 而不是 long：{@code sum(case ...)} 在没有任何匹配行时返回 null，
 * 基本类型会在构造记录时抛 NPE。
 */
public record SellerOrderRow(Long sellerId, Long completed, Long measured,
                             Long onTime, Long disputed, Long total) {

    static long value(Long field) {
        return field == null ? 0L : field;
    }

    /** 已完成单数，用于「暂无评分 · 已完成 N 单」 */
    public long completedCount() {
        return value(completed);
    }

    /**
     * 准时率 %。<b>没有可测样本时返回 null，而不是 100</b>——
     * S6 之前的订单没有 due_at，把「没测量」显示成「全部准时」是伪造数据。
     */
    public Double onTimeRate() {
        long samples = value(measured);
        return samples == 0 ? null : round(value(onTime) * 100.0 / samples);
    }

    /** 纠纷率 %，分母是全部未取消的接单 */
    public Double disputeRate() {
        long samples = value(total);
        return samples == 0 ? null : round(value(disputed) * 100.0 / samples);
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
