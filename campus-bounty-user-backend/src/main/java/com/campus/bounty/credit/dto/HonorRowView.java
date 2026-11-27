package com.campus.bounty.credit.dto;

import java.math.BigDecimal;

/**
 * 匿名表彰榜的一行。
 *
 * <p>没有 userId、没有昵称、没有学院——匿名是<b>构造出来的</b>：这个类里根本没有
 * 能定位到人的字段，所以不存在「忘了脱敏」这种失败模式。
 * 席位号就是本期名次。
 */
public record HonorRowView(int seat, String display, JurorLevel level,
                           int effectiveReviews, BigDecimal agreeRate) {
}
