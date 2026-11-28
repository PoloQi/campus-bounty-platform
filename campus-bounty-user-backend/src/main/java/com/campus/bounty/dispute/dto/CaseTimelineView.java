package com.campus.bounty.dispute.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 案件时间线。只读聚合，不新增表：所有事件都来自已有记录的真实时间戳，
 * 不去"补写"任何没有发生过的事。
 */
public record CaseTimelineView(List<Event> events) {

    /**
     * 一条事件。type 用大写下划线常量，前端据此选图标与配色；
     * title 给人看，detail 放金额、轮次、结论这些具体数字。
     */
    public record Event(LocalDateTime at, String type, String title, String detail) {
    }
}
