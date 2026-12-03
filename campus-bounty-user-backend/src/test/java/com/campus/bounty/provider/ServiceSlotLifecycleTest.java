package com.campus.bounty.provider;

import com.campus.bounty.common.BizException;
import com.campus.bounty.support.ProviderFixtures;
import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.trade.TradeOrderService;
import com.campus.bounty.trade.TradePost;
import com.campus.bounty.trade.TradePostService;
import com.campus.bounty.trade.dto.ServicePublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 档期生命周期。
 *
 * <p>重点是「释放」这件事发生在四个不同的入口：买家取消、协商一致退款、争议裁决退款、完成。
 * 逐个入口各验一次，因为任何一条漏掉，后果都不是显示错误，而是这个时段永久卖不出去。
 */
@SpringBootTest
@ActiveProfiles("test")
class ServiceSlotLifecycleTest {
    @Autowired
    ServiceProviderService providerService;
    @Autowired
    ServiceSlotService slotService;
    @Autowired
    ServiceSlotRepository slotRepository;
    @Autowired
    ServiceProviderRepository providerRepository;
    @Autowired
    TradePostService postService;
    @Autowired
    TradeOrderService orderService;
    @Autowired
    TradeOrderRepository orderRepository;
    @Autowired
    UserService userService;
    @Autowired
    WalletService walletService;

    @Test
    void overlapping_slots_and_past_slots_are_rejected() {
        User provider = register("slot_rules_provider");
        TradePost post = publish(provider, "20.00");

        var first = ProviderFixtures.slot(slotService, post.getId(), provider.getId(), 3);
        // 「9:00-12:00」与「10:00-11:00」开始时间不同但确实冲突：只比 start_at 会漏
        LocalDateTime inside = first.startAt().plusMinutes(30);
        var clash = new com.campus.bounty.provider.dto.SlotCreateReq();
        clash.setStartAt(inside);
        clash.setEndAt(inside.plusMinutes(30));
        BizException overlap = assertThrows(BizException.class,
                () -> slotService.create(post.getId(), provider.getId(), clash));
        assertTrue(overlap.getMessage().contains("重叠"), overlap.getMessage());

        var backwards = new com.campus.bounty.provider.dto.SlotCreateReq();
        backwards.setStartAt(LocalDateTime.now().plusDays(5).withHour(15));
        backwards.setEndAt(LocalDateTime.now().plusDays(5).withHour(14));
        assertThrows(BizException.class, () -> slotService.create(post.getId(), provider.getId(), backwards));

        var past = new com.campus.bounty.provider.dto.SlotCreateReq();
        past.setStartAt(LocalDateTime.now().minusDays(1));
        past.setEndAt(LocalDateTime.now().minusDays(1).plusHours(2));
        assertThrows(BizException.class, () -> slotService.create(post.getId(), provider.getId(), past));
    }

    @Test
    void only_the_provider_can_manage_slots_of_the_post() {
        User provider = register("slot_owner_provider");
        User stranger = register("slot_owner_stranger");
        TradePost post = publish(provider, "20.00");
        var slot = ProviderFixtures.slot(slotService, post.getId(), provider.getId(), 2);

        assertThrows(BizException.class, () -> slotService.close(post.getId(), slot.id(), stranger.getId()));
        assertThrows(BizException.class, () -> slotService.slotsOfPost(post.getId(), stranger.getId()));
    }

    @Test
    void booked_slot_cannot_be_closed_but_cancel_releases_it() {
        User provider = register("slot_booked_provider");
        User buyer = register("slot_booked_buyer");
        walletService.recharge(buyer.getId(), new BigDecimal("30.00"));
        TradePost post = publish(provider, "10.00");
        var slot = ProviderFixtures.slot(slotService, post.getId(), provider.getId(), 2);

        TradeOrder order = orderService.buy(post.getId(), buyer.getId(), slot.id());

        BizException booked = assertThrows(BizException.class,
                () -> slotService.close(post.getId(), slot.id(), provider.getId()));
        assertTrue(booked.getMessage().contains("已被预约"), booked.getMessage());

        orderService.cancel(order.getId(), buyer.getId());

        ServiceSlot released = slotRepository.findById(slot.id()).orElseThrow();
        assertEquals(ServiceSlotStatus.OPEN, released.getStatus());
        assertNull(released.getOrderId());
        // 释放之后可以被下一位买家买走，且能绑上新的订单
        walletService.recharge(buyer.getId(), new BigDecimal("30.00"));
        TradeOrder again = orderService.buy(post.getId(), buyer.getId(), slot.id());
        assertEquals(again.getId(),
                slotRepository.findById(slot.id()).orElseThrow().getOrderId());
    }

    @Test
    void cancelling_an_order_whose_slot_already_passed_closes_the_slot_instead_of_reopening() {
        User provider = register("slot_expired_provider");
        User buyer = register("slot_expired_buyer");
        walletService.recharge(buyer.getId(), new BigDecimal("30.00"));
        TradePost post = publish(provider, "10.00");
        var slot = ProviderFixtures.slot(slotService, post.getId(), provider.getId(), 2);
        TradeOrder order = orderService.buy(post.getId(), buyer.getId(), slot.id());

        // 把时段拨到过去，模拟「约的时间已经过了才取消」
        ServiceSlot moved = slotRepository.findById(slot.id()).orElseThrow();
        moved.setStartAt(LocalDateTime.now().minusHours(3));
        moved.setEndAt(LocalDateTime.now().minusHours(1));
        slotRepository.save(moved);

        orderService.cancel(order.getId(), buyer.getId());

        // 置回 OPEN 是个陷阱：它永远不会再被买，只会一直堆在档期列表里
        assertEquals(ServiceSlotStatus.CLOSED, slotRepository.findById(slot.id()).orElseThrow().getStatus());
    }

    @Test
    void refund_agreement_and_disputed_refund_release_the_slot() {
        User provider = register("slot_refund_provider");
        User buyer = register("slot_refund_buyer");
        walletService.recharge(buyer.getId(), new BigDecimal("60.00"));
        TradePost post = publish(provider, "10.00");

        var agreementSlot = ProviderFixtures.slot(slotService, post.getId(), provider.getId(), 4);
        TradeOrder agreementOrder = orderService.buy(post.getId(), buyer.getId(), agreementSlot.id());
        // 协商一致退款要求订单处于 REFUNDING：这里直接落到该状态，只验「退款后档期怎么变」
        TradeOrder refunding = orderRepository.findById(agreementOrder.getId()).orElseThrow();
        refunding.setStatus(OrderStatus.REFUNDING);
        orderRepository.save(refunding);
        orderService.closeByRefundAgreement(refunding, new BigDecimal("10.00"));
        assertEquals(ServiceSlotStatus.OPEN,
                slotRepository.findById(agreementSlot.id()).orElseThrow().getStatus());

        var disputedSlot = ProviderFixtures.slot(slotService, post.getId(), provider.getId(), 5);
        TradeOrder disputedOrder = orderService.buy(post.getId(), buyer.getId(), disputedSlot.id());
        TradeOrder disputed = orderRepository.findById(disputedOrder.getId()).orElseThrow();
        disputed.setStatus(OrderStatus.DISPUTED);
        orderRepository.save(disputed);
        // 全额退款给买家：订单落 CANCELLED，时段就该还回去
        orderService.settleDisputed(disputed.getId(), new BigDecimal("10.00"), BigDecimal.ZERO);
        assertEquals(ServiceSlotStatus.OPEN,
                slotRepository.findById(disputedSlot.id()).orElseThrow().getStatus());
    }

    @Test
    void completing_an_order_closes_the_slot_as_completed() {
        User provider = register("slot_done_provider");
        User buyer = register("slot_done_buyer");
        walletService.recharge(buyer.getId(), new BigDecimal("30.00"));
        TradePost post = publish(provider, "10.00");
        var slot = ProviderFixtures.slot(slotService, post.getId(), provider.getId(), 2);

        TradeOrder order = orderService.buy(post.getId(), buyer.getId(), slot.id());
        orderService.deliver(order.getId(), provider.getId(),
                new com.campus.bounty.trade.dto.DeliverReq("已完成", java.util.List.of("/uploads/demo.png")));
        orderService.confirm(order.getId(), buyer.getId());

        assertEquals(ServiceSlotStatus.COMPLETED,
                slotRepository.findById(slot.id()).orElseThrow().getStatus());
    }

    @Test
    void store_lists_only_open_services_with_their_next_slot() {
        User provider = register("slot_store_provider");
        TradePost post = publish(provider, "10.00");
        ProviderFixtures.slot(slotService, post.getId(), provider.getId(), 6);
        ProviderFixtures.slot(slotService, post.getId(), provider.getId(), 7);

        var store = providerService.store(provider.getId());

        assertEquals(1, store.serviceCount());
        assertEquals(2, store.services().get(0).openSlotCount());
        assertNotNull(store.services().get(0).nextSlot(), "店铺卡片要显示「最近可约」");
        assertEquals(post.getId(), store.services().get(0).nextSlot().postId());
        assertEquals(2, slotService.bookableSlots(post.getId()).size());
    }

    @Test
    void unapproved_shop_is_not_reachable() {
        User provider = register("slot_hidden_provider");
        publish(provider, "10.00");
        ServiceProvider shop = providerRepository.findByUserId(provider.getId()).orElseThrow();
        shop.setStatus(ServiceProviderStatus.SUSPENDED);
        providerRepository.save(shop);

        assertThrows(BizException.class, () -> providerService.store(provider.getId()));
    }

    private TradePost publish(User provider, String price) {
        ProviderFixtures.openShop(providerRepository, provider.getId());
        ServicePublishReq request = new ServicePublishReq();
        request.setTitle("档期测试服务");
        request.setDescription("档期生命周期用例");
        request.setPrice(new BigDecimal(price));
        request.setCategory("学习");
        return postService.publishService(provider.getId(), request);
    }

    private User register(String username) {
        return userService.register(username, "123456", "123456", "档期测试");
    }
}
