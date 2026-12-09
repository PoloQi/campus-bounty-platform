package com.campus.bounty.assistant.dto;

import java.util.List;

/**
 * 结构化卡片。类型只有 {@code wallet / credit / provider / refund / dispute} 五种，
 * 前端遇到未知类型会整卡丢弃——宁可少一张卡，也不要把一个不认识的块渲染成半张表格。
 *
 * @param tone info / positive / warning / danger
 */
public record AssistantCard(String type, String title, String tone,
                            List<AssistantCardItem> items, List<AssistantCardAction> actions) {
}
