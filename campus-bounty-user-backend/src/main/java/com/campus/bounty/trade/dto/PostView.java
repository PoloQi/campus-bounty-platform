package com.campus.bounty.trade.dto;

import com.campus.bounty.provider.dto.ProviderSummary;
import com.campus.bounty.provider.dto.SlotView;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradePost;
import lombok.Data;

import java.util.List;

/**
 * 交易帖详情。
 *
 * <p>{@code provider} / {@code slots} 只对技能服务有值，悬赏为 null / 空列表。
 * 不做条件化 DTO：前端拿到的形状必须稳定，否则每个使用方都要写一份
 * 「先判断 type 再决定读哪个字段」的分支。
 */
@Data
public class PostView {
    private TradePost post;
    private TradeOrder order;
    /** 服务者摘要：店铺名、信用、履约、历史成交。悬赏为 null */
    private ProviderSummary provider;
    /**
     * 可约档期。悬赏为空列表；服务可能有值但为空——那是「还没补档期」，
     * 前端据此禁用购买并提示服务者去排档期，而不是把服务当成下架。
     */
    private List<SlotView> slots = List.of();

    /**
     * 服务订单的交付余量（小时）。一口价直购没有档期可以作为起点，
     * 交付期限从下单时刻起算，前端要据此把「多久内交付」写清楚。
     */
    private int serviceDueHours;

    public PostView(TradePost post, TradeOrder order) {
        this.post = post;
        this.order = order;
    }

    public PostView(TradePost post, TradeOrder order, ProviderSummary provider, List<SlotView> slots) {
        this.post = post;
        this.order = order;
        this.provider = provider;
        this.slots = slots == null ? List.of() : slots;
    }
}
