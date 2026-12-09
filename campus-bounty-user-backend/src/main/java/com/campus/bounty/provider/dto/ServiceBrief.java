package com.campus.bounty.provider.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 店铺页上的一张服务卡片。带 {@code nextSlot}，买家一眼就能看到「最近能约到什么时候」；
 * {@code billingMode} 决定卡片把价格读成「一次」还是「每小时」。
 */
public record ServiceBrief(Long id, String title, String description, String category, BigDecimal price,
                           String images, int openSlotCount, SlotView nextSlot, LocalDateTime createdAt,
                           com.campus.bounty.trade.ServiceBillingMode billingMode) {
}
