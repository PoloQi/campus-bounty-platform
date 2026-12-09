package com.campus.bounty.assistant.dto;

import java.util.List;

/**
 * 提问请求。
 *
 * <p>刻意<b>没有</b> userId：用户身份只取当前 token。
 * 客户端即使多传一个 userId，Jackson 也只会忽略它——这是「查不到他人数据」的第一道防线。
 */
public record AssistantChatReq(String message, List<History> history, String page) {

    /** 历史消息。只接受 user / assistant，客户端传 system 会被丢弃 */
    public record History(String role, String content) {
    }
}
