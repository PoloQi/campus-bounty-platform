package com.campus.bounty.dispute;

import java.math.BigDecimal;

/**
 * 邀请候选的投影。只带排序真正用到的两列，不把整行 User 读进内存。
 *
 * <p>{@code fulfilPoints} 是 {@code coalesce} 后的值：缺信用行的存量用户按最高档处理，
 * 否则内连接会把「从没被 S6 覆盖到的人」全部排除在邀请池之外。
 */
public record JurorCandidate(Long userId, BigDecimal fulfilPoints) {
}
