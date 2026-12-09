package com.campus.bounty.assistant.dto;

import java.util.List;

/**
 * 提问响应。
 *
 * <p>{@code cards} 与 {@code warnings} 由后端生成，是权威数据；{@code answer} 只做结论与解读。
 * 三个列表永远不是 null——前端少一层判空，就少一处「undefined.map」的白屏。
 */
public record AssistantChatResp(String answer, List<AssistantLink> links, List<AssistantCard> cards,
                                List<String> warnings, int remainingToday, int dailyLimit) {
}
