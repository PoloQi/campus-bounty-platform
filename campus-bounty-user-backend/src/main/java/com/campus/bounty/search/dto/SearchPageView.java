package com.campus.bounty.search.dto;

import com.campus.bounty.community.Post;
import com.campus.bounty.trade.TradePost;

/**
 * 一次搜索的响应。
 *
 * <p>{@code empty=true} 表示关键词为空——此时两组都是空数组，且<b>没有执行任何查询</b>。
 * 旧实现把空关键词当成「匹配一切」，一次搜索会把全表读进 JVM。
 */
public record SearchPageView(String keyword, boolean empty,
                             SearchGroupView<Post> posts,
                             SearchGroupView<TradePost> tradePosts) {
}
