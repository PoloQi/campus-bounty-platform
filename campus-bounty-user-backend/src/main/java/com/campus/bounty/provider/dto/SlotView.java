package com.campus.bounty.provider.dto;

import com.campus.bounty.provider.ServiceSlot;

import java.time.LocalDateTime;

/**
 * 档期视图。
 *
 * <p>{@code bookable} 由服务端算：若让前端自己比较 {@code startAt > now}，
 * 客户端时钟一歪就会出现「按钮亮着、点了报错」或者「明明能买却没有入口」。
 */
public record SlotView(Long id, Long postId, LocalDateTime startAt, LocalDateTime endAt,
                       String status, Long orderId, boolean bookable) {

    public static SlotView of(ServiceSlot slot, LocalDateTime now) {
        return new SlotView(slot.getId(), slot.getPostId(), slot.getStartAt(), slot.getEndAt(),
                slot.getStatus().name(), slot.getOrderId(), slot.bookable(now));
    }
}
