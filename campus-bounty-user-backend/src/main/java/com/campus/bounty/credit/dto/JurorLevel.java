package com.campus.bounty.credit.dto;

import java.math.BigDecimal;

/**
 * 评审成长等级。
 *
 * <p>必须<b>同时</b>看数量与一致率：只按票数会鼓励刷量，只按一致率会鼓励一律投多数票。
 * 两条一起才算「认真看完证据且判断靠谱」。
 */
public enum JurorLevel {
    TRAINEE("见习", 0, new BigDecimal("0.00")),
    BRONZE("三级评审员", 5, new BigDecimal("0.50")),
    SILVER("二级评审员", 12, new BigDecimal("0.60")),
    GOLD("一级评审员", 25, new BigDecimal("0.70"));

    private final String label;
    private final int minReviews;
    private final BigDecimal minAgreeRate;

    JurorLevel(String label, int minReviews, BigDecimal minAgreeRate) {
        this.label = label;
        this.minReviews = minReviews;
        this.minAgreeRate = minAgreeRate;
    }

    /** 从高到低取第一个双条件都满足的等级 */
    public static JurorLevel of(int effectiveReviews, BigDecimal agreeRate) {
        for (JurorLevel level : new JurorLevel[]{GOLD, SILVER, BRONZE}) {
            if (effectiveReviews >= level.minReviews && agreeRate.compareTo(level.minAgreeRate) >= 0) {
                return level;
            }
        }
        return TRAINEE;
    }

    public String label() {
        return label;
    }

    public int minReviews() {
        return minReviews;
    }

    public BigDecimal minAgreeRate() {
        return minAgreeRate;
    }
}
