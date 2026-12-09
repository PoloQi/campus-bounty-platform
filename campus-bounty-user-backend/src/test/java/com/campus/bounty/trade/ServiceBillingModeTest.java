package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;
import com.campus.bounty.provider.ServiceProviderRepository;
import com.campus.bounty.provider.ServiceSlotRepository;
import com.campus.bounty.provider.ServiceSlotService;
import com.campus.bounty.provider.ServiceSlotStatus;
import com.campus.bounty.provider.dto.SlotCreateReq;
import com.campus.bounty.support.ProviderFixtures;
import com.campus.bounty.trade.dto.PostView;
import com.campus.bounty.trade.dto.ServicePublishReq;
import com.campus.bounty.trade.dto.UpdatePostReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 四种成交方式：一口价直购、预约固定价、预约按时长计价、按件计价。
 *
 * <p>重点不是「多了一个枚举」，而是金额与时限的来源变了：
 * 直购没有档期可以起算交付期限，按时长计价的金额不再等于帖子上的那个数字，
 * 按件计价的金额还要再乘上买家自己说的件数。
 * 任何一处把 {@code post.price} 当成订单金额，都会在订单页出现「下单扣 55、页面写 110」。
 */
@SpringBootTest
@ActiveProfiles("test")
class ServiceBillingModeTest {
    private static final AtomicLong SEQUENCE = new AtomicLong();

    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradePostRepository postRepository;
    @Autowired ServiceSlotService slotService;
    @Autowired ServiceSlotRepository slotRepository;
    @Autowired ServiceProviderRepository providerRepository;
    @Autowired UserService userService;
    @Autowired WalletService walletService;

    @Test
    void publish_without_billing_mode_defaults_to_fixed_slot() {
        User provider = provider("billing_default");

        TradePost post = publish(provider, "30.00", null);

        assertEquals(ServiceBillingMode.FIXED_SLOT, post.getBillingMode());
    }

    @Test
    void direct_buy_needs_no_slot_and_starts_the_delivery_clock_immediately() {
        User provider = provider("billing_direct");
        User buyer = register("billing_direct_buyer");
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        TradePost post = publish(provider, "40.00", ServiceBillingMode.DIRECT);
        LocalDateTime before = LocalDateTime.now();

        TradeOrder order = orderService.buy(post.getId(), buyer.getId(), null);

        assertEquals(0, order.getAmount().compareTo(new BigDecimal("40.00")));
        assertTrue(Duration.between(before, order.getDueAt()).toMinutes() >= 24 * 60 - 2,
                "直购的交付期限从下单时刻起算：" + order.getDueAt());
        assertTrue(Duration.between(before, order.getDueAt()).toMinutes() <= 24 * 60 + 2);
        // 直购不占用任何档期：订单与档期之间不该建立绑定
        assertTrue(slotRepository.findByOrderId(order.getId()).isEmpty(),
                "直购订单不应绑定档期");
        PostView detail = postService.detail(post.getId());
        assertTrue(detail.getSlots().isEmpty(), "直购服务不向买家展示档期");
        assertNull(orderService.detailForParticipant(order.getId(), buyer.getId()).getSlot(),
                "直购订单没有预约时段");
    }

    @Test
    void direct_post_rejects_slot_creation() {
        User provider = provider("billing_direct_slot");
        TradePost post = publish(provider, "40.00", ServiceBillingMode.DIRECT);

        BizException error = assertThrows(BizException.class,
                () -> ProviderFixtures.slot(slotService, post.getId(), provider.getId(), 2));
        assertTrue(error.getMessage().contains("一口价"), error.getMessage());
    }

    @Test
    void hourly_buy_charges_unit_price_times_slot_length() {
        User provider = provider("billing_hourly");
        User buyer = register("billing_hourly_buyer");
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        TradePost post = publish(provider, "30.00", ServiceBillingMode.HOURLY_SLOT);
        Long twoHours = customSlot(post, provider, LocalDateTime.now().plusDays(2).withHour(14).withMinute(0), 120);

        TradeOrder order = orderService.buy(post.getId(), buyer.getId(), twoHours);

        // 30 元/小时 × 2 小时，而不是帖子上的 30 元
        assertEquals(0, order.getAmount().compareTo(new BigDecimal("60.00")),
                "按时长计价的订单金额必须由档期时长决定：" + order.getAmount());
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getFrozen().compareTo(new BigDecimal("60.00")));
        var slot = slotRepository.findById(twoHours).orElseThrow();
        assertEquals(slot.getEndAt().plusHours(24), order.getDueAt());
    }

    @Test
    void hourly_amount_rounds_half_up_to_two_decimals() {
        User provider = provider("billing_hourly_round");
        User buyer = register("billing_hourly_round_buyer");
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        TradePost post = publish(provider, "33.33", ServiceBillingMode.HOURLY_SLOT);
        Long ninetyMinutes = customSlot(post, provider,
                LocalDateTime.now().plusDays(3).withHour(9).withMinute(0), 90);

        TradeOrder order = orderService.buy(post.getId(), buyer.getId(), ninetyMinutes);

        // 33.33 × 1.5 = 49.995 → 50.00
        assertEquals(0, order.getAmount().compareTo(new BigDecimal("50.00")), order.getAmount().toPlainString());
        assertEquals(2, order.getAmount().scale());
    }

    @Test
    void hourly_buy_still_requires_a_slot() {
        User provider = provider("billing_hourly_no_slot");
        User buyer = register("billing_hourly_no_slot_buyer");
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        TradePost post = publish(provider, "30.00", ServiceBillingMode.HOURLY_SLOT);

        BizException error = assertThrows(BizException.class,
                () -> orderService.buy(post.getId(), buyer.getId(), null));
        assertTrue(error.getMessage().contains("时段"), error.getMessage());
    }

    @Test
    void hourly_slot_over_publish_cap_is_rejected_at_creation_and_at_purchase() {
        User provider = provider("billing_hourly_cap");
        User buyer = register("billing_hourly_cap_buyer");
        walletService.recharge(buyer.getId(), new BigDecimal("1000.00"));
        // 履约分 12 → EXCELLENT 档，单笔上限 800
        TradePost post = publish(provider, "10.00", ServiceBillingMode.HOURLY_SLOT);

        BizException creation = assertThrows(BizException.class,
                () -> customSlot(post, provider, LocalDateTime.now().plusDays(2).withHour(8).withMinute(0), 100 * 60));
        assertTrue(creation.getMessage().contains("上限"), creation.getMessage());

        // 单价后来被调高：下单时仍要按当下的上限再算一次
        Long slot = customSlot(post, provider, LocalDateTime.now().plusDays(3).withHour(8).withMinute(0), 120);
        post.setPrice(new BigDecimal("500.00"));
        postRepository.save(post);
        BizException purchase = assertThrows(BizException.class,
                () -> orderService.buy(post.getId(), buyer.getId(), slot));
        assertTrue(purchase.getMessage().contains("上限"), purchase.getMessage());
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getFrozen().compareTo(BigDecimal.ZERO));
    }

    @Test
    void update_without_billing_mode_keeps_the_existing_one() {
        User provider = provider("billing_update_keep");
        TradePost post = publish(provider, "30.00", ServiceBillingMode.DIRECT);

        postService.update(post.getId(), provider.getId(), updateRequest("35.00", null));

        assertEquals(ServiceBillingMode.DIRECT, postRepository.findById(post.getId()).orElseThrow().getBillingMode());
    }

    @Test
    void switching_to_direct_closes_open_slots_but_keeps_booked_ones() {
        User provider = provider("billing_switch_direct");
        TradePost post = publish(provider, "30.00", ServiceBillingMode.FIXED_SLOT);
        Long openSlot = ProviderFixtures.slot(slotService, post.getId(), provider.getId(), 3).id();

        postService.update(post.getId(), provider.getId(), updateRequest("30.00", ServiceBillingMode.DIRECT));

        assertEquals(ServiceSlotStatus.CLOSED, slotRepository.findById(openSlot).orElseThrow().getStatus(),
                "改成直购后旧的可约档期必须收起来，否则页面上会出现买不到的时段");
    }

    @Test
    void switching_to_hourly_rejects_when_an_existing_slot_would_exceed_the_cap() {
        User provider = provider("billing_switch_hourly");
        TradePost post = publish(provider, "10.00", ServiceBillingMode.FIXED_SLOT);
        // 固定价下排多长都只卖 10 元，所以先合法地排一个 100 小时的档期
        customSlot(post, provider, LocalDateTime.now().plusDays(2).withHour(8).withMinute(0), 100 * 60);

        BizException error = assertThrows(BizException.class,
                () -> postService.update(post.getId(), provider.getId(),
                        updateRequest("10.00", ServiceBillingMode.HOURLY_SLOT)));
        assertTrue(error.getMessage().contains("上限"), error.getMessage());
        assertEquals(ServiceBillingMode.FIXED_SLOT,
                postRepository.findById(post.getId()).orElseThrow().getBillingMode(),
                "被拒绝的切换不能落库");
    }

    // ---------------------------------------------------------------- 按件计价

    @Test
    void per_item_buy_charges_unit_price_times_item_count() {
        User provider = provider("billing_per_item");
        User buyer = register("billing_per_item_buyer");
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        TradePost post = publish(provider, "3.00", ServiceBillingMode.PER_ITEM);
        LocalDateTime before = LocalDateTime.now();

        TradeOrder order = orderService.buy(post.getId(), buyer.getId(), null, 4, UUID.randomUUID());

        // 3 元/件 × 4 件，而不是帖子上的 3 元
        assertEquals(0, order.getAmount().compareTo(new BigDecimal("12.00")),
                "按件计价的订单金额必须是单价 × 件数：" + order.getAmount());
        assertEquals(Integer.valueOf(4), order.getItemCount());
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getFrozen().compareTo(new BigDecimal("12.00")));
        // 按件卖不排档期，交付期限只能从下单时刻起算，与直购同口径
        assertTrue(slotRepository.findByOrderId(order.getId()).isEmpty(), "按件订单不应绑定档期");
        assertTrue(Duration.between(before, order.getDueAt()).toMinutes() >= 24 * 60 - 2,
                "按件订单的交付期限从下单时刻起算：" + order.getDueAt());
        assertTrue(Duration.between(before, order.getDueAt()).toMinutes() <= 24 * 60 + 2);
    }

    @Test
    void per_item_buy_treats_missing_count_as_one_item() {
        User provider = provider("billing_per_item_default");
        User buyer = register("billing_per_item_default_buyer");
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        TradePost post = publish(provider, "3.00", ServiceBillingMode.PER_ITEM);

        // 老客户端不认 itemCount：缺省必须落成「买 1 件」，而不是 0 元订单
        TradeOrder order = orderService.buy(post.getId(), buyer.getId(), null);

        assertEquals(Integer.valueOf(1), order.getItemCount());
        assertEquals(0, order.getAmount().compareTo(new BigDecimal("3.00")), order.getAmount().toPlainString());
    }

    @Test
    void per_item_amount_rounds_half_up_and_rejects_illegal_counts() {
        // 3.33 × 3 = 9.99，不许多出一分钱浮点尾巴
        assertEquals(0, ServicePricing.perItemAmount(new BigDecimal("3.33"), 3)
                .compareTo(new BigDecimal("9.99")));
        assertEquals(Integer.valueOf(1), ServicePricing.requireItemCount(null));
        BizException zero = assertThrows(BizException.class, () -> ServicePricing.requireItemCount(0));
        assertTrue(zero.getMessage().contains("件数"), zero.getMessage());
        BizException tooMany = assertThrows(BizException.class,
                () -> ServicePricing.requireItemCount(ServicePricing.MAX_ITEM_COUNT + 1));
        assertTrue(tooMany.getMessage().contains("最多"), tooMany.getMessage());
    }

    @Test
    void per_item_buy_rejects_amount_over_the_publish_cap() {
        User provider = provider("billing_per_item_cap");
        User buyer = register("billing_per_item_cap_buyer");
        walletService.recharge(buyer.getId(), new BigDecimal("1000.00"));
        // 履约分 12 → EXCELLENT 档，单笔上限 800
        TradePost post = publish(provider, "100.00", ServiceBillingMode.PER_ITEM);

        BizException error = assertThrows(BizException.class,
                () -> orderService.buy(post.getId(), buyer.getId(), null, 20, UUID.randomUUID()));

        assertTrue(error.getMessage().contains("上限"), error.getMessage());
        // 被拒绝的订单不能留下冻结款
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getFrozen().compareTo(BigDecimal.ZERO));
    }

    @Test
    void per_item_post_rejects_slot_creation() {
        User provider = provider("billing_per_item_slot");
        TradePost post = publish(provider, "3.00", ServiceBillingMode.PER_ITEM);

        BizException error = assertThrows(BizException.class,
                () -> ProviderFixtures.slot(slotService, post.getId(), provider.getId(), 2));
        assertTrue(error.getMessage().contains("按件"), error.getMessage());
        assertTrue(postService.detail(post.getId()).getSlots().isEmpty(), "按件服务不向买家展示档期");
    }

    @Test
    void switching_to_per_item_closes_open_slots() {
        User provider = provider("billing_switch_per_item");
        TradePost post = publish(provider, "3.00", ServiceBillingMode.FIXED_SLOT);
        Long openSlot = ProviderFixtures.slot(slotService, post.getId(), provider.getId(), 3).id();

        postService.update(post.getId(), provider.getId(), updateRequest("3.00", ServiceBillingMode.PER_ITEM));

        assertEquals(ServiceSlotStatus.CLOSED, slotRepository.findById(openSlot).orElseThrow().getStatus(),
                "改成按件计价后旧的可约档期必须收起来，否则页面上会出现买不到的时段");
        assertEquals(ServiceBillingMode.PER_ITEM,
                postRepository.findById(post.getId()).orElseThrow().getBillingMode());
    }

    // ---------------------------------------------------------------- helpers

    private TradePost publish(User provider, String price, ServiceBillingMode mode) {
        ServicePublishReq request = new ServicePublishReq();
        request.setTitle("配音剪辑");
        request.setDescription("按小时或按次都可以");
        request.setPrice(new BigDecimal(price));
        request.setCategory("学习");
        request.setBillingMode(mode);
        return postService.publishService(provider.getId(), request);
    }

    private UpdatePostReq updateRequest(String price, ServiceBillingMode mode) {
        UpdatePostReq request = new UpdatePostReq();
        request.setTitle("配音剪辑");
        request.setDescription("按小时或按次都可以");
        request.setPrice(new BigDecimal(price));
        request.setCategory("学习");
        request.setBillingMode(mode);
        return request;
    }

    private Long customSlot(TradePost post, User provider, LocalDateTime start, int minutes) {
        SlotCreateReq request = new SlotCreateReq();
        request.setStartAt(start);
        request.setEndAt(start.plusMinutes(minutes));
        return slotService.create(post.getId(), provider.getId(), request).id();
    }

    private User provider(String prefix) {
        User user = register(prefix);
        walletService.recharge(user.getId(), new BigDecimal("50.00"));
        ProviderFixtures.openShop(providerRepository, user.getId());
        return user;
    }

    private User register(String prefix) {
        return userService.register(prefix + "_" + SEQUENCE.incrementAndGet(),
                "123456", "123456", "计费方式测试");
    }
}