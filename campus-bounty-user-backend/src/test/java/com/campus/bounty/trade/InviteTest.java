package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;
import com.campus.bounty.credit.CreditEvent;
import com.campus.bounty.credit.FulfilService;
import com.campus.bounty.credit.FulfilTier;
import com.campus.bounty.notification.Notification;
import com.campus.bounty.notification.NotificationRepository;
import com.campus.bounty.notification.NotificationTypes;
import com.campus.bounty.trade.dto.InviteReq;
import com.campus.bounty.trade.dto.InviteView;
import com.campus.bounty.trade.dto.PostView;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
class InviteTest {
    private static final AtomicLong SEQUENCE = new AtomicLong();

    @Autowired
    TradePostService postService;
    @Autowired
    TradeOrderService orderService;
    @Autowired
    TradePostRepository postRepository;
    @Autowired
    TradeOrderRepository orderRepository;
    @Autowired
    UserService userService;
    @Autowired
    WalletService walletService;
    @Autowired
    FulfilService fulfilService;
    @Autowired
    NotificationRepository notificationRepository;
    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void invite_creates_targeted_post_and_freezes_bounty() {
        User inviter = register("inviter");
        User invitee = register("invitee");
        recharge(inviter);

        TradePost post = postService.publishInvite(inviter.getId(), request(invitee.getId(), "30.00"),
                UUID.randomUUID());

        assertEquals(invitee.getId(), post.getInvitedSellerId());
        assertEquals(PostStatus.OPEN, post.getStatus());
        TradeOrder order = orderRepository.findByPostId(post.getId()).orElseThrow();
        assertEquals(OrderStatus.PENDING, order.getStatus());
        assertEquals(inviter.getId(), order.getBuyerId());
        assertNull(order.getSellerId());
        assertEquals(0, new BigDecimal("30.00").compareTo(frozen(inviter.getId())));
    }

    @Test
    void only_the_invited_user_can_accept() {
        User inviter = register("inviter2");
        User invitee = register("invitee2");
        User outsider = register("outsider2");
        recharge(inviter);

        TradePost post = postService.publishInvite(inviter.getId(), request(invitee.getId(), "20.00"),
                UUID.randomUUID());
        TradeOrder order = orderRepository.findByPostId(post.getId()).orElseThrow();

        assertThrows(BizException.class, () -> orderService.accept(order.getId(), outsider.getId()));
        assertEquals(OrderStatus.PENDING, orderRepository.findById(order.getId()).orElseThrow().getStatus());

        TradeOrder accepted = orderService.accept(order.getId(), invitee.getId());
        assertEquals(OrderStatus.IN_PROGRESS, accepted.getStatus());
        assertEquals(invitee.getId(), accepted.getSellerId());
        assertEquals(PostStatus.LOCKED, postRepository.findById(post.getId()).orElseThrow().getStatus());
    }

    @Test
    void invite_rejects_self_invitation() {
        User inviter = register("self");
        recharge(inviter);

        assertThrows(BizException.class, () -> postService.publishInvite(inviter.getId(),
                request(inviter.getId(), "10.00"), UUID.randomUUID()));
        assertEquals(0, new BigDecimal("0.00").compareTo(frozen(inviter.getId())));
    }

    @Test
    void invite_is_rejected_when_invitee_has_no_capacity() {
        User inviter = register("poor");
        User invitee = register("capacity");
        recharge(inviter);
        // BLOCKED 档（负分）只能接 ≤20 元；走 apply 而非 JDBC，确保锁内回读刷新持久化上下文
        fulfilService.apply(invitee.getId(), CreditEvent.EVENT_LIABLE, new BigDecimal("-13"),
                "TEST", SEQUENCE.incrementAndGet(), "测试：压到 BLOCKED 档");
        assertEquals(FulfilTier.BLOCKED, fulfilService.summaryOf(invitee.getId()).tier(),
                "前置条件：被邀请人应已被压到 BLOCKED 档");

        assertThrows(BizException.class, () -> postService.publishInvite(inviter.getId(),
                request(invitee.getId(), "50.00"), UUID.randomUUID()));
        assertEquals(0, new BigDecimal("0.00").compareTo(frozen(inviter.getId())));
    }

    @Test
    void invited_bounty_is_hidden_from_public_hall() {
        User inviter = register("hall");
        User invitee = register("hallin");
        recharge(inviter);
        String namespace = "hid" + System.nanoTime();
        TradePost post = postService.publishInvite(inviter.getId(), request(invitee.getId(), "10.00", namespace),
                UUID.randomUUID());

        assertFalse(ids(postService.hall(PostType.BOUNTY, null, namespace, "rank")).contains(post.getId()));
        assertFalse(ids(postService.hall(PostType.BOUNTY, null, namespace, "time")).contains(post.getId()));
        assertTrue(ids(postService.hallMine(inviter.getId())).contains(post.getId()), "发布者自己的列表仍可见");
    }

    @Test
    void invite_pushes_notification_to_invitee() {
        User inviter = register("notify");
        User invitee = register("notifyin");
        recharge(inviter);
        TradePost post = postService.publishInvite(inviter.getId(), request(invitee.getId(), "12.00"),
                UUID.randomUUID());

        List<Notification> notices = notificationRepository.findByUserIdOrderByIdDesc(invitee.getId())
                .stream()
                .filter(note -> NotificationTypes.BOUNTY_INVITE.equals(note.getType())
                        && post.getId().equals(note.getRefId()))
                .toList();

        assertEquals(1, notices.size());
        assertTrue(notices.get(0).getContent().length() <= 300, "通知内容不得超过列宽");
        assertTrue(notices.get(0).getContent().contains(post.getTitle()));
    }

    @Test
    void invite_request_is_idempotent() {
        User inviter = register("idem");
        User invitee = register("idemin");
        recharge(inviter);
        UUID key = UUID.randomUUID();
        InviteReq request = request(invitee.getId(), "15.00");

        TradePost first = postService.publishInvite(inviter.getId(), request, key);
        TradePost second = postService.publishInvite(inviter.getId(), request, key);

        assertEquals(first.getId(), second.getId(), "同一幂等键必须返回同一帖子");
        assertEquals(0, new BigDecimal("15.00").compareTo(frozen(inviter.getId())), "冻结只发生一次");
        long notices = notificationRepository.findByUserIdOrderByIdDesc(invitee.getId()).stream()
                .filter(note -> NotificationTypes.BOUNTY_INVITE.equals(note.getType())
                        && first.getId().equals(note.getRefId()))
                .count();
        assertEquals(1, notices, "通知只发一次");
    }

    @Test
    void invite_detail_is_restricted_to_publisher_and_invitee() {
        User inviter = register("detail");
        User invitee = register("detailin");
        User outsider = register("detailout");
        recharge(inviter);
        TradePost post = postService.publishInvite(inviter.getId(), request(invitee.getId(), "10.00"),
                UUID.randomUUID());

        PostView publisherView = postService.detailForViewer(post.getId(), inviter.getId());
        PostView inviteeView = postService.detailForViewer(post.getId(), invitee.getId());
        assertEquals(post.getId(), publisherView.getPost().getId());
        assertEquals(post.getId(), inviteeView.getPost().getId());
        assertThrows(BizException.class, () -> postService.detailForViewer(post.getId(), outsider.getId()));
    }

    @Test
    void invitee_inbox_returns_invitation() {
        User inviter = register("inbox");
        User invitee = register("inboxin");
        User outsider = register("inboxout");
        recharge(inviter);
        TradePost post = postService.publishInvite(inviter.getId(), request(invitee.getId(), "18.00"),
                UUID.randomUUID());

        List<InviteView> mine = postService.invitesFor(invitee.getId());
        assertTrue(mine.stream().anyMatch(view -> view.postId().equals(post.getId())
                && view.orderId() != null && view.publisherId().equals(inviter.getId())));
        assertTrue(postService.invitesFor(outsider.getId()).stream()
                .noneMatch(view -> view.postId().equals(post.getId())));
    }

    @Test
    void invite_rejects_unknown_or_inactive_invitee() {
        User inviter = register("bad");
        recharge(inviter);

        assertThrows(BizException.class, () -> postService.publishInvite(inviter.getId(),
                request(Long.MAX_VALUE, "10.00"), UUID.randomUUID()));

        User banned = register("banned");
        jdbcTemplate.update("update t_user set status = 'BANNED' where id = ?", banned.getId());
        assertThrows(BizException.class, () -> postService.publishInvite(inviter.getId(),
                request(banned.getId(), "10.00"), UUID.randomUUID()));
    }

    private InviteReq request(long inviteeId, String price) {
        return request(inviteeId, price, null);
    }

    private InviteReq request(long inviteeId, String price, String namespace) {
        InviteReq request = new InviteReq();
        request.setInviteeId(inviteeId);
        request.setTitle("定向邀请 " + (namespace == null ? SEQUENCE.incrementAndGet() : namespace));
        request.setDescription("定向邀请测试用例");
        request.setPrice(new BigDecimal(price));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(2));
        return request;
    }

    private User register(String prefix) {
        User user = userService.register("inv_" + prefix + "_" + SEQUENCE.incrementAndGet(),
                "123456", "123456", "用户" + prefix);
        fulfilService.ensure(user.getId());
        return user;
    }

    private void recharge(User user) {
        walletService.recharge(user.getId(), new BigDecimal("200.00"));
    }

    private BigDecimal frozen(Long userId) {
        BigDecimal value = jdbcTemplate.queryForObject(
                "select frozen from wallet where user_id = ?", BigDecimal.class, userId);
        return value == null ? BigDecimal.ZERO : value;
    }

    private List<Long> ids(List<TradePost> posts) {
        return posts.stream().map(TradePost::getId).toList();
    }
}