package com.campus.bounty.assistant.dto;

/**
 * 助手状态。{@code available = enabled && API key 非空 && 知识库已加载}。
 *
 * <p>前端拿不到这个接口或 available=false 时一律隐藏入口（fail-closed）：
 * 显示一个点开就报错的悬浮球，比不显示更伤体验。
 */
public record AssistantStatusView(boolean enabled, boolean available, int dailyLimit, int remainingToday) {
}
