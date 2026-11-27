package com.campus.bounty.credit;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 重算取数的投影行。
 *
 * <p>只取算分需要的五个字段，而不是把 Review 实体捞回来：一页 50 个用户可能对应
 * 上千条评价，实体化会连带把治理列一起读进来，在 2 连接的共享库上白吃内存。
 */
public record ReviewScoreRow(Long toUserId, Long reviewerId, Integer score,
                             BigDecimal weight, LocalDateTime createdAt) {

    public ReputeCalculator.Input toInput() {
        return new ReputeCalculator.Input(reviewerId, createdAt, score, weight);
    }
}
