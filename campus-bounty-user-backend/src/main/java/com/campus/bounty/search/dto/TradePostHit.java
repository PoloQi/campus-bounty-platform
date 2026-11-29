package com.campus.bounty.search.dto;

import com.campus.bounty.trade.TradePost;

/** 交易帖命中项与相关度：标题命中优先于描述命中，理由同 {@link PostHit} */
public record TradePostHit(TradePost post, int rank) {
}
