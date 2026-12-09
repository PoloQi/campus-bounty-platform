package com.campus.bounty.assistant;

import java.util.List;

/**
 * 模型客户端。只有一个方法：给一串消息，要一段回答。
 *
 * <p>刻意没有流式、没有 tool use、没有会话状态——助手是「一次请求一次回答」，
 * 每一层都少一个可以出错的地方。
 */
public interface LlmClient {

    /**
     * @throws LlmException 上游错误、配置错误或空答案
     */
    String complete(List<LlmMessage> messages);
}
