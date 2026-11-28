package com.campus.bounty.message.dto;

/** HTTP 发送私信的请求体，WebSocket 不可用时的兜底通道。 */
public record SendMessageReq(Long toId, String content) {
}