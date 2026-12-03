package com.campus.bounty.support;

import com.campus.bounty.provider.ServiceProvider;
import com.campus.bounty.provider.ServiceProviderRepository;
import com.campus.bounty.provider.ServiceProviderStatus;
import com.campus.bounty.provider.ServiceSlotService;
import com.campus.bounty.provider.dto.SlotCreateReq;
import com.campus.bounty.provider.dto.SlotView;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 服务者与档期的测试夹具。
 *
 * <p>为什么资格记录直接写库：自动初筛要求「3 条有效评价或 5 笔完成订单」，
 * 而绝大多数交易用例只关心「下单/交付/退款」，不该为此先跑 5 笔真实订单。
 * 资格判定的正反两面由 {@code ServiceProviderApplyTest} 单独覆盖，
 * 这里只负责把被测场景的前置条件摆好。
 */
public final class ProviderFixtures {
    private ProviderFixtures() {
    }

    /** 直接落一条 APPROVED 服务者记录（跳过初筛），返回实体 */
    public static ServiceProvider openShop(ServiceProviderRepository repository, Long userId) {
        return openShop(repository, userId, "测试服务铺");
    }

    public static ServiceProvider openShop(ServiceProviderRepository repository, Long userId, String shopName) {
        ServiceProvider shop = repository.findByUserId(userId).orElseGet(ServiceProvider::new);
        shop.setUserId(userId);
        shop.setStatus(ServiceProviderStatus.APPROVED);
        shop.setShopName(shopName);
        shop.setShopIntro("测试店铺");
        shop.setAppliedAt(LocalDateTime.now());
        shop.setReviewedAt(LocalDateTime.now());
        shop.setReviewComment("测试夹具：直接通过");
        shop.setSnapshotCreditScore(new BigDecimal("4.50"));
        shop.setSnapshotFulfilPoints(new BigDecimal("12.0"));
        return repository.save(shop);
    }

    /** 在服务帖上排一个「daysAhead 天后的 14:00-16:00」档期 */
    public static SlotView slot(ServiceSlotService slotService, Long postId, Long providerId, int daysAhead) {
        LocalDateTime start = LocalDateTime.now().plusDays(daysAhead)
                .withHour(14).withMinute(0).withSecond(0).withNano(0);
        SlotCreateReq request = new SlotCreateReq();
        request.setStartAt(start);
        request.setEndAt(start.plusHours(2));
        return slotService.create(postId, providerId, request);
    }
}
