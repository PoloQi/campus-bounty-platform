package com.campus.bounty.assistant.dto;

import java.util.List;

/**
 * 页面入口。{@code page} 必须在 {@code AssistantPageRouter} 的白名单内，
 * {@code args} 每项匹配 {@code ^[a-zA-Z0-9_-]{1,32}$}。
 *
 * <p>前端据此调用 {@code routeHref(page, ...args)}，不使用任何模型生成的 URL。
 */
public record AssistantLink(String label, String page, List<String> args) {
}
