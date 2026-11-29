package com.campus.bounty.trade.dto;

import com.campus.bounty.trade.TradePost;

import java.util.List;

/**
 * 大厅一页。
 *
 * <p>{@code nextCursor} 为 null 表示到底了；有值就一定能继续翻（{@code hasMore}）。
 * 两个字段同时给出是为了让前端不必用「少于 size」来自行推断——
 * 最后一页刚好满页时，那种推断会多请求一次空页。
 */
public record HallPageView(List<TradePost> items, String nextCursor, boolean hasMore) {
    public static HallPageView empty() {
        return new HallPageView(List.of(), null, false);
    }
}
