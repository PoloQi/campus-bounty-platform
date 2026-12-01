package com.campus.bounty.community;

/**
 * 「我的收藏」分页用的行投影：收藏 id 当游标，帖子本体当展示内容。
 *
 * <p>用 record 而不是 {@code Object[]}：构造函数表达式能直接映射，
 * 免得调用方到处 {@code (Post) row[1]} 强转。
 */
public record FavoriteRow(Long favoriteId, Post post) {
}
