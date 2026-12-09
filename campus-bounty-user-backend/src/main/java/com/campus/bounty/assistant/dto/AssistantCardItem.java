package com.campus.bounty.assistant.dto;

/**
 * 卡片的一行。{@code emphasis} 标出「最该看的那一行」（例如退款「等待你答复」）。
 */
public record AssistantCardItem(String label, String value, String hint, boolean emphasis) {
}
