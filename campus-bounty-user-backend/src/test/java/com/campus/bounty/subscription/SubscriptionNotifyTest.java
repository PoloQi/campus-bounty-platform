package com.campus.bounty.subscription;

import com.campus.bounty.common.BizException;
import com.campus.bounty.notification.Notification;
import com.campus.bounty.notification.NotificationRepository;
import com.campus.bounty.notification.NotificationTypes;
import com.campus.bounty.trade.TradePost;
import com.campus.bounty.trade.TradePostService;
import com.campus.bounty.trade.dto.InviteReq;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 新单订阅（O-5）。
 *
 * <p>断言全部直接调发布服务与订阅服务，不经过 HTTP：
 * 订阅是「发布成功之后顺手做的事」，把它挂在控制器上测不到真正的事务边界。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class SubscriptionNotifyTest {
    private static final AtomicLong SEQUENCE = new AtomicLong();

    @Autowired SubscriptionService subscriptionService;
    @Autowired SubscriptionProperties properties;
    @Autowired TradePostService postService;
    @Autowired UserService userService;
    @Autowired WalletService walletService;
    @Autowired NotificationRepository notificationRepository;

    @Test
    void matching_post_pushes_notification_with_deep_link() {
        User subscriber = register("sub_match");
        User publisher = publisher("pub_match");
        subscriptionService.create(subscriber.getId(), "快递", "跑腿", null);

        TradePost post = publish(publisher, "代取快递", "跑腿", "5.00");

        List<Notification> notices = matches(subscriber.getId());
        assertEquals(1, notices.size());
        assertEquals(post.getId(), notices.get(0).getRefId(), "通知必须能直达那一单");
        assertTrue(notices.get(0).getContent().contains("代取快递"));
    }

    @Test
    void non_matching_post_is_silent() {
        User subscriber = register("sub_nomatch");
        User publisher = publisher("pub_nomatch");
        subscriptionService.create(subscriber.getId(), "快递", "跑腿", null);

        publish(publisher, "帮忙做 PPT", "设计制作", "20.00");

        assertTrue(matches(subscriber.getId()).isEmpty(), "分类与关键词都不符时不推送");
    }

    @Test
    void daily_cap_merges_into_one_digest() {
        User subscriber = register("sub_cap");
        User publisher = publisher("pub_cap");
        subscriptionService.create(subscriber.getId(), null, "跑腿", null);

        int total = properties.getDailyPushCap() + 3;
        for (int index = 0; index < total; index++) {
            publish(publisher, "跑腿单 " + index, "跑腿", "5.00");
        }

        long singles = matches(subscriber.getId()).size();
        assertEquals(properties.getDailyPushCap(), singles, "单推不得超过每日上限");

        List<Notification> digests = notificationRepository.findByUserIdOrderByIdDesc(subscriber.getId())
                .stream().filter(note -> NotificationTypes.BOUNTY_MATCH_DIGEST.equals(note.getType()))
                .toList();
        assertEquals(1, digests.size(), "超限后同一天只保留一条汇总");
        assertTrue(digests.get(0).getContent().contains(String.valueOf(total - properties.getDailyPushCap())),
                "汇总要说明合并了几条：" + digests.get(0).getContent());
    }

    @Test
    void unsubscribed_user_receives_nothing() {
        User subscriber = register("sub_none");
        User publisher = publisher("pub_none");
        subscriptionService.create(subscriber.getId(), null, "跑腿", null);
        List<com.campus.bounty.subscription.dto.SubscriptionView> mine = subscriptionService.mine(subscriber.getId());
        subscriptionService.delete(subscriber.getId(), mine.get(0).id());

        publish(publisher, "跑腿单", "跑腿", "5.00");

        assertTrue(matches(subscriber.getId()).isEmpty(), "退订后完全静默");
    }

    @Test
    void invited_post_never_triggers_subscription() {
        User subscriber = register("sub_invited");
        User publisher = register("pub_invited");
        walletService.recharge(publisher.getId(), new BigDecimal("100.00"));
        subscriptionService.create(subscriber.getId(), null, "跑腿", null);

        InviteReq request = new InviteReq();
        request.setInviteeId(subscriber.getId());
        request.setTitle("定向跑腿单");
        request.setDescription("只给一个人接");
        request.setPrice(new BigDecimal("5.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        postService.publishInvite(publisher.getId(), request, UUID.randomUUID());

        assertTrue(matches(subscriber.getId()).isEmpty(), "定向邀请不该走订阅推送");
    }

    @Test
    void subscription_requires_at_least_one_condition() {
        User subscriber = register("sub_empty");
        assertThrows(BizException.class, () -> subscriptionService.create(subscriber.getId(), null, null, null));
        assertThrows(BizException.class, () -> subscriptionService.create(subscriber.getId(), "  ", "", null));
    }

    @Test
    void notification_ws_is_proxied_in_dev_and_nginx() throws IOException {
        String vite = Files.readString(Path.of("..", "frontend", "vite.config.js"), StandardCharsets.UTF_8);
        String nginx = Files.readString(Path.of("..", "frontend", "nginx.conf"), StandardCharsets.UTF_8);

        assertTrue(vite.contains("/ws/notify"), "开发代理必须覆盖 /ws/notify，否则订阅推送永远收不到");
        assertTrue(nginx.contains("location /ws/") || nginx.contains("location = /ws/notify"),
                "生产 nginx 必须代理通知通道");
        assertNotNull(vite);
    }

    // ---------------------------------------------------------------- helpers

    private List<Notification> matches(Long userId) {
        return notificationRepository.findByUserIdOrderByIdDesc(userId).stream()
                .filter(note -> NotificationTypes.BOUNTY_MATCH.equals(note.getType()))
                .toList();
    }

    private User publisher(String prefix) {
        User user = register(prefix);
        walletService.recharge(user.getId(), new BigDecimal("1000.00"));
        return user;
    }

    private TradePost publish(User publisher, String title, String category, String price) {
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("订阅测试描述");
        request.setPrice(new BigDecimal(price));
        request.setCategory(category);
        request.setDeadline(LocalDateTime.now().plusDays(1));
        return postService.publish(publisher.getId(), request, UUID.randomUUID());
    }

    private User register(String prefix) {
        return userService.register(prefix + "_" + SEQUENCE.incrementAndGet(),
                "123456", "123456", "订阅测试");
    }
}
