package com.campus.bounty.trade;

import com.campus.bounty.notification.Notification;
import com.campus.bounty.notification.NotificationService;
import com.campus.bounty.support.DeliveryFixtures;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
class AutoConfirmTest {
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired WalletService walletService;
    @Autowired UserService userService;
    @Autowired NotificationService notificationService;
    @Autowired AppealService appealService;
    @Autowired TradeProperties tradeProperties;
    @Autowired JdbcTemplate jdbcTemplate;

    // AC-S4-06：交付满 auto-confirm-hours 自动结算
    @Test
    void confirming_order_past_deadline_is_auto_settled() {
        User buyer = register("auto_buyer");
        User seller = register("auto_seller");
        TradeOrder order = deliveredOrder(buyer, seller, "自动确认");
        backdate(order.getId(), tradeProperties.getAutoConfirmHours() + 1);

        assertTrue(orderService.autoConfirm(order.getId()));

        assertTrue(orderRepository.findById(order.getId()).orElseThrow().getStatus() == OrderStatus.COMPLETED);
        assertEquals(0, walletService.getOrCreate(seller.getId()).getBalance()
                .compareTo(new BigDecimal("5.00")));
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getFrozen().compareTo(BigDecimal.ZERO));
        assertTrue(notificationService.list(seller.getId()).stream()
                .anyMatch(n -> TradeOrderService.AUTO_CONFIRMED.equals(n.getType())));
        assertTrue(notificationService.list(buyer.getId()).stream()
                .anyMatch(n -> TradeOrderService.AUTO_CONFIRMED.equals(n.getType())));
    }

    @Test
    void fresh_confirming_order_is_left_alone() {
        User buyer = register("auto_fresh_buyer");
        User seller = register("auto_fresh_seller");
        TradeOrder order = deliveredOrder(buyer, seller, "尚未到期");

        assertFalse(orderService.autoConfirm(order.getId()));

        assertTrue(orderRepository.findById(order.getId()).orElseThrow().getStatus() == OrderStatus.CONFIRMING);
    }

    // 争议中的订单不进自动放款，否则一申诉就被系统放款，申诉等于没提
    @Test
    void disputed_order_is_never_auto_settled() {
        User buyer = register("auto_dispute_buyer");
        User seller = register("auto_dispute_seller");
        TradeOrder order = deliveredOrder(buyer, seller, "争议中");
        appealService.open(order.getId(), buyer.getId(), "货不对板");
        backdate(order.getId(), tradeProperties.getAutoConfirmHours() + 1);

        assertFalse(orderService.autoConfirm(order.getId()));

        assertTrue(orderRepository.findById(order.getId()).orElseThrow().getStatus() == OrderStatus.DISPUTED);
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getFrozen()
                .compareTo(new BigDecimal("5.00")));
    }

    @Test
    void reminder_is_sent_once_inside_window() {
        User buyer = register("auto_remind_buyer");
        User seller = register("auto_remind_seller");
        TradeOrder order = deliveredOrder(buyer, seller, "到期前提醒");
        int hours = tradeProperties.getAutoConfirmHours();
        int before = tradeProperties.getConfirmRemindBeforeHours();
        // 落在 [auto-confirm-remind-before, auto-confirm) 这个窗口里
        backdate(order.getId(), hours - before + 1);

        orderService.remindBeforeAutoConfirm(order.getId());
        orderService.remindBeforeAutoConfirm(order.getId());

        long reminders = notificationService.list(buyer.getId()).stream()
                .filter(n -> TradeOrderService.CONFIRM_REMINDER.equals(n.getType()))
                .filter(n -> order.getId().equals(n.getRefId()))
                .count();
        assertEquals(1, reminders);
        assertTrue(orderRepository.findById(order.getId()).orElseThrow().getStatus() == OrderStatus.CONFIRMING);
    }

    @Test
    void reminder_is_skipped_before_window_opens() {
        User buyer = register("auto_early_buyer");
        User seller = register("auto_early_seller");
        TradeOrder order = deliveredOrder(buyer, seller, "窗口未开");

        orderService.remindBeforeAutoConfirm(order.getId());

        assertTrue(notificationService.list(buyer.getId()).stream()
                .noneMatch(n -> TradeOrderService.CONFIRM_REMINDER.equals(n.getType())));
    }

    // 扫描条件本身也要测：到期查询与提醒查询必须互不重叠
    @Test
    void scan_queries_split_due_and_remind_windows() {
        User buyer = register("auto_scan_buyer");
        User seller = register("auto_scan_seller");
        TradeOrder due = deliveredOrder(buyer, seller, "扫描到期");
        TradeOrder reminding = deliveredOrder(buyer, seller, "扫描提醒");
        TradeOrder fresh = deliveredOrder(buyer, seller, "扫描新鲜");
        int hours = tradeProperties.getAutoConfirmHours();
        int before = tradeProperties.getConfirmRemindBeforeHours();
        backdate(due.getId(), hours + 1);
        backdate(reminding.getId(), hours - before + 1);

        LocalDateTime deadline = orderService.autoConfirmDeadline();
        PageRequest batch = PageRequest.of(0, 100);

        List<Long> dueIds = orderRepository.findAutoConfirmDueIds(deadline, batch);
        assertTrue(dueIds.contains(due.getId()));
        assertFalse(dueIds.contains(reminding.getId()));
        assertFalse(dueIds.contains(fresh.getId()));

        List<Long> remindIds = orderRepository.findConfirmReminderIds(
                LocalDateTime.now().minusHours(hours - before), deadline,
                TradeOrderService.CONFIRM_REMINDER, batch);
        assertTrue(remindIds.contains(reminding.getId()));
        assertFalse(remindIds.contains(due.getId()));
        assertFalse(remindIds.contains(fresh.getId()));
    }

    /** 把交付时间往前推 hours 小时，模拟"已经过去很久" */
    private void backdate(Long orderId, int hours) {
        jdbcTemplate.update("update trade_order set updated_at = ? where id = ?",
                LocalDateTime.now().minusHours(hours), orderId);
    }

    private TradeOrder deliveredOrder(User buyer, User seller, String title) {
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("自动确认测试");
        request.setPrice(new BigDecimal("5.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder order = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        orderService.accept(order.getId(), seller.getId());
        return orderService.deliver(order.getId(), seller.getId(), DeliveryFixtures.online());
    }

    private User register(String username) {
        return userService.register(username, "123456", "123456", "自动确认测试");
    }
}
