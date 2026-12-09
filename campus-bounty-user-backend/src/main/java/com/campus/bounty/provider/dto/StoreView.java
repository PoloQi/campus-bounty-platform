package com.campus.bounty.provider.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 店铺主页聚合。
 *
 * <p>一次请求把「这个人是谁、靠不靠谱、在卖什么、最近能约到什么时候」全部给出来：
 * 买家进店铺是为了决定「要不要买他」，分四次请求只会把决定拖成四次等待。
 */
public record StoreView(ProviderSummary provider, String nickname, String avatar, String bio,
                        String coverUrl, LocalDateTime providerSince, long serviceCount,
                        long completedOrders, long reviewCount, List<ServiceBrief> services) {
}
