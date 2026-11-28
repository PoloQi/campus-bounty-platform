package com.campus.bounty.credit;

import java.math.BigDecimal;

/**
 * 达人榜查询的构造器投影。
 *
 * <p>只取展示与建榜所需的列，不把 {@code t_user_credit} 的整行读进内存。
 */
public record TakerRow(Long userId, String nickname, String avatar,
                       BigDecimal creditScore, int ordersCompleted,
                       BigDecimal ontimeRate, BigDecimal fulfilPoints) {
}