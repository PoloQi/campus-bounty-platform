package com.campus.bounty.review.dto;

import com.campus.bounty.review.Review;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 管理端评价治理行。
 *
 * <p>只有这里才有 {@code weight} 与 {@code flags}——治理依据必须给治理者看，
 * 但绝不能出现在用户端的 {@link ReviewView} 里。
 */
@Data
public class AdminReviewRow {
    private Long id;
    private Long orderId;
    private Long fromUserId;
    private Long toUserId;
    private String content;
    private Integer score;
    private String status;
    private BigDecimal weight;
    private String flags;
    private LocalDateTime createdAt;

    public static AdminReviewRow of(Review review) {
        AdminReviewRow row = new AdminReviewRow();
        row.id = review.getId();
        row.orderId = review.getOrderId();
        row.fromUserId = review.getFromUserId();
        row.toUserId = review.getToUserId();
        row.content = review.getContent();
        row.score = review.getScore();
        row.status = review.getStatus() == null ? null : review.getStatus().name();
        row.weight = review.getWeight();
        row.flags = review.getFlags();
        row.createdAt = review.getCreatedAt();
        return row;
    }
}
