package com.campus.bounty.assistant;

import java.util.List;

/**
 * 预取结果：快照 + 读到了什么 + 没读什么 + 失败了什么。
 *
 * <p>{@code dropped} 要进 Prompt（「未读取，不要猜测」），
 * {@code warnings} 要进响应（前端会用固定文案提示「某模块暂时无法读取」）。
 */
public record AssistantContextResult(
        AssistantContextSnapshot snapshot,
        List<AssistantContextModule> loaded,
        List<AssistantContextModule> dropped,
        List<String> warnings) {

    public static AssistantContextResult none(List<AssistantContextModule> dropped) {
        return new AssistantContextResult(AssistantContextSnapshot.empty(), List.of(), dropped, List.of());
    }

    public boolean hasAnyContext() {
        return snapshot.wallet() != null || snapshot.credit() != null || snapshot.provider() != null
                || snapshot.refunds().loaded() || snapshot.disputes().loaded();
    }
}
