package com.campus.bounty.trade.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 一条定向邀请。
 *
 * <p>不含需求描述、地址与发布者联系方式：被邀请人点进帖子详情再看全文，
 * 列表接口只负责让人认得出「谁邀请、什么标题、多少钱、什么时候截止」，
 * 以及 S7 新增的「这条邀请现在是什么状态、我看过没有、什么时候失效」。
 *
 * <p>{@code inviteeId/inviteeNickname} 只在「我发出的」这一侧填充：
 * 收到邀请的人不需要在收件箱里看到自己的 id。
 */
public record InviteView(Long postId, Long orderId, Long publisherId, String publisherNickname,
                         String title, BigDecimal price, String category,
                         LocalDateTime deadline, String postStatus, String orderStatus,
                         LocalDateTime createdAt,
                         String inviteStatus, boolean read, LocalDateTime readAt,
                         LocalDateTime expireAt, Long inviteeId, String inviteeNickname) {
}