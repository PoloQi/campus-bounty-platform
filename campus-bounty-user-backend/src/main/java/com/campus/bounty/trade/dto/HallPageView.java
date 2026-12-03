package com.campus.bounty.trade.dto;

import com.campus.bounty.provider.dto.ProviderSummary;
import com.campus.bounty.provider.dto.SlotView;
import com.campus.bounty.trade.TradePost;

import java.util.List;
import java.util.Map;

/**
 * 大厅一页。
 *
 * <p>{@code nextCursor} 为 null 表示到底了；有值就一定能继续翻（{@code hasMore}）。
 * 两个字段同时给出是为了让前端不必用「少于 size」来自行推断——
 * 最后一页刚好满页时，那种推断会多请求一次空页。
 *
 * <p>{@code providers} / {@code nextSlots} 只在对 {@code type=SERVICE} 分页时填充：
 * 卡片上要画「认证徽标」和「最近可约」，若让前端逐张卡再查一次，
 * 一页 12 张就是 12 次往返且会出现先后到达的闪烁。悬赏页两表为空。
 */
public record HallPageView(List<TradePost> items, String nextCursor, boolean hasMore,
                           Map<Long, ProviderSummary> providers, Map<Long, SlotView> nextSlots) {

    public HallPageView(List<TradePost> items, String nextCursor, boolean hasMore) {
        this(items, nextCursor, hasMore, Map.of(), Map.of());
    }

    public static HallPageView empty() {
        return new HallPageView(List.of(), null, false);
    }
}
