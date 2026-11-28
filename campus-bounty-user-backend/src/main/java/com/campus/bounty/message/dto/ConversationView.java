package com.campus.bounty.message.dto;

import java.time.LocalDateTime;

/** 最近会话的一行：对方身份 + 最后一条消息摘要。 */
public record ConversationView(
        Long peerId,
        String nickname,
        String avatar,
        Long lastMessageId,
        String lastMessage,
        LocalDateTime lastMessageAt,
        Long lastMessageFromId) {
}