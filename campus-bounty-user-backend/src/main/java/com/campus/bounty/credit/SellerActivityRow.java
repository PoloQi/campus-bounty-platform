package com.campus.bounty.credit;

import java.time.LocalDateTime;

/**
 * 接单人的最近活跃时刻。
 *
 * <p>全仓没有 last_login / last_active 字段（红线 7：不新增个人行为埋点），
 * 所以用「作为卖家的最近一笔订单更新时间」派生。它表达的是「这个人最近还在接活」，
 * 比登录时间更贴近达人榜要回答的问题。
 */
public record SellerActivityRow(Long sellerId, LocalDateTime lastActiveAt) {
}
