package com.campus.bounty.trade.dto;

import java.time.LocalDateTime;

/**
 * 今日邀请配额。
 *
 * <p>把 {@code limit/used/remaining/resetAt} 一起返回，是为了让「配额用完了」
 * 变成一句可核对的提示，而不是一个没有解释的拒绝。
 */
public record InviteQuotaView(int limit, int used, int remaining, LocalDateTime resetAt) {
}
