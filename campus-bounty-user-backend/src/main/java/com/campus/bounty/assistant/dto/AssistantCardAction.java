package com.campus.bounty.assistant.dto;

import java.util.List;

/**
 * 卡片上的动作。只有跳转，没有写操作——助手的卡片里出现不了一个「确认收货」按钮。
 */
public record AssistantCardAction(String label, String page, List<String> args) {
}
