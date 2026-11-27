package com.campus.bounty.review.dto;

import lombok.Data;

import java.util.Map;

/**
 * 评价治理统计。
 *
 * <p>{@code averageScore} 可以为 null（库里一条星级都没有）——
 * 没有样本时返回 null 比返回 0.0 诚实，0 分看起来像「全员差评」。
 */
@Data
public class ReviewStatsView {
    private long pendingAppeals;
    private long riskyReviews;
    private long foldedReviews;
    private long hiddenReviews;
    private long upheldAppeals;
    private long handledAppeals;
    private Double averageScore;
    private Map<String, Long> tierCounts;
}
