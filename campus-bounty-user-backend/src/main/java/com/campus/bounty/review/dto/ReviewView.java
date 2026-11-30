package com.campus.bounty.review.dto;

import com.campus.bounty.review.Review;
import com.campus.bounty.review.ReviewStatus;
import lombok.Getter;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

/**
 * 评价的用户端视图。
 *
 * <p>刻意不含 {@code weight} 与 {@code flags}：那是平台为什么给这条评价降权的内部依据，
 * 发给普通用户等于把防刷规则摊给对方看。同理不含三项子分——已拍板对外只展示综合分。
 *
 * <p>不再直接序列化 {@link Review} 实体，否则将来给表加任何治理列都会自动泄漏到接口里。
 */
@Getter
public class ReviewView {
    private Long id;
    private Long orderId;
    private Long fromUserId;
    /** 评价方展示名：昵称；昵称缺失时后端兜底「同学 #id」，前端不必自己拼编号 */
    private String fromNickname;
    private Long toUserId;
    private String content;
    private Integer score;
    private List<String> tags;
    private List<String> images;
    private String status;
    private String appendContent;
    private LocalDateTime appendedAt;
    private String reply;
    private LocalDateTime repliedAt;
    /** 有星级且未被停用计分。历史一句话评价为 false，前端据此显示「未评星」 */
    private boolean scored;
    private LocalDateTime createdAt;

    public static ReviewView of(Review review, String fromNickname) {
        ReviewView view = new ReviewView();
        view.id = review.getId();
        view.orderId = review.getOrderId();
        view.fromUserId = review.getFromUserId();
        view.fromNickname = fromNickname;
        view.toUserId = review.getToUserId();
        view.content = review.getContent();
        view.score = review.getScore();
        view.tags = split(review.getTags());
        view.images = split(review.getImages());
        view.status = review.getStatus() == null ? ReviewStatus.VISIBLE.name() : review.getStatus().name();
        view.appendContent = review.getAppendContent();
        view.appendedAt = review.getAppendedAt();
        view.reply = review.getReply();
        view.repliedAt = review.getRepliedAt();
        view.scored = review.getScore() != null;
        view.createdAt = review.getCreatedAt();
        return view;
    }

    private static List<String> split(String joined) {
        if (joined == null || joined.isBlank()) {
            return Collections.emptyList();
        }
        return List.of(joined.split(","));
    }
}
