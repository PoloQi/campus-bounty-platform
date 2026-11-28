package com.campus.bounty.trade.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 我收到的定向邀请。
 *
 * <p>不含需求描述、地址与发布者联系方式：被邀请人点进帖子详情再看全文，
 * 列表接口只负责让人认得出「谁邀请、什么标题、多少钱、什么时候截止」。
 */
public record InviteView(Long postId, Long orderId, Long publisherId, String publisherNickname,
                         String title, BigDecimal price, String category,
                         LocalDateTime deadline, String postStatus, String orderStatus,
                         LocalDateTime createdAt) {
}