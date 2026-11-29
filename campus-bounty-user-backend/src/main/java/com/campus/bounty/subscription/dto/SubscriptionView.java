package com.campus.bounty.subscription.dto;

import com.campus.bounty.subscription.BountySubscription;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订阅视图。
 *
 * <p>只含条件本身与启用状态：订阅是「我对什么感兴趣」，不该顺带暴露
 * 谁发布、谁订阅过——那是另一个人的事。
 */
public record SubscriptionView(Long id, String keyword, String category, BigDecimal minAmount,
                               boolean enabled, LocalDateTime createdAt, LocalDateTime updatedAt) {
    public static SubscriptionView of(BountySubscription subscription) {
        return new SubscriptionView(subscription.getId(), subscription.getKeyword(),
                subscription.getCategory(), subscription.getMinAmount(), subscription.isEnabled(),
                subscription.getCreatedAt(), subscription.getUpdatedAt());
    }
}
