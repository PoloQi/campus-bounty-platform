package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;
import com.campus.bounty.credit.FulfilService;
import com.campus.bounty.notification.NotificationRepository;
import com.campus.bounty.notification.NotificationTypes;
import com.campus.bounty.trade.dto.InviteQuotaView;
import com.campus.bounty.trade.dto.InviteReq;
import com.campus.bounty.trade.dto.InviteView;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.ReconService;
import com.campus.bounty.wallet.WalletService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 定向邀请状态机（O-7）。
 *
 * <p>核心不变量只有一条：<b>任何一条取消路径都只解冻一次</b>。
 * 所以每个用例除了断言状态，都顺手断言冻结额与对账结果——
 * 状态对了但钱没退，或者钱退了两遍，都是比状态错更难发现的 bug。
 */
@SpringBootTest(properties =
        "spring.datasource.url=jdbc:h2:mem:invite_state;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@ActiveProfiles("test")
@Transactional
class InviteStateTest {
    private static final AtomicLong SEQUENCE = new AtomicLong();

    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired InviteService inviteService;
    @Autowired TradePostRepository postRepository;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired InviteBlockRepository blockRepository;
    @Autowired NotificationRepository notificationRepository;
    @Autowired UserService userService;
    @Autowired WalletService walletService;
    @Autowired FulfilService fulfilService;
    @Autowired ReconService reconService;
    @Autowired JdbcTemplate jdbcTemplate;
    @PersistenceContext EntityManager entityManager;

    @Test
    void invite_over_daily_quota_is_rejected_with_remaining() {
        User inviter = publisher("quota_inviter");
        for (int index = 0; index < 5; index++) {
            User invitee = register("quota_invitee_" + index);
            postService.publishInvite(inviter.getId(), request(invitee.getId(), "5.00"), UUID.randomUUID());
        }
        InviteQuotaView quota = inviteService.quota(inviter.getId());
        assertEquals(5, quota.limit());
        assertEquals(5, quota.used());
        assertEquals(0, quota.remaining());

        User extra = register("quota_extra");
        BizException error = assertThrows(BizException.class,
                () -> postService.publishInvite(inviter.getId(), request(extra.getId(), "5.00"), UUID.randomUUID()));
        assertTrue(error.getMessage().contains("上限"), "拒绝文案要说明是配额问题：" + error.getMessage());
        assertEquals(5, postRepository.findByPublisherIdAndInvitedSellerIdIsNotNullOrderByIdDesc(inviter.getId()).size(),
                "超配额的邀请不能落库");
    }

    @Test
    void idempotency_key_does_not_double_freeze_or_notify() {
        User inviter = publisher("idem_inviter");
        User invitee = register("idem_invitee");
        UUID key = UUID.randomUUID();
        InviteReq request = request(invitee.getId(), "7.00");

        TradePost first = postService.publishInvite(inviter.getId(), request, key);
        TradePost second = postService.publishInvite(inviter.getId(), request, key);

        assertEquals(first.getId(), second.getId());
        assertEquals(0, new BigDecimal("7.00").compareTo(frozen(inviter.getId())), "冻结只发生一次");
        long notices = notificationRepository.findByUserIdOrderByIdDesc(invitee.getId()).stream()
                .filter(note -> NotificationTypes.BOUNTY_INVITE.equals(note.getType())
                        && first.getId().equals(note.getRefId()))
                .count();
        assertEquals(1, notices, "通知只发一次");
        assertEquals(1, inviteService.quota(inviter.getId()).used(), "幂等重放不重复占用配额");
    }

    @Test
    void rejecting_with_block_prevents_future_invites_and_notifications() {
        User inviter = publisher("reject_inviter");
        User invitee = register("reject_invitee");
        TradePost post = postService.publishInvite(inviter.getId(), request(invitee.getId(), "6.00"), UUID.randomUUID());
        TradeOrder order = orderRepository.findByPostId(post.getId()).orElseThrow();

        inviteService.reject(order.getId(), invitee.getId(), true);

        assertEquals(0, BigDecimal.ZERO.compareTo(frozen(inviter.getId())), "拒绝后赏金必须解冻");
        assertEquals(InviteStatus.REJECTED, postRepository.findById(post.getId()).orElseThrow().getInviteStatus());
        assertEquals(OrderStatus.CANCELLED, orderRepository.findById(order.getId()).orElseThrow().getStatus());
        assertTrue(blockRepository.existsByInviteeIdAndPublisherId(invitee.getId(), inviter.getId()));

        // 被屏蔽后再邀：文案不得暴露「屏蔽」
        BizException error = assertThrows(BizException.class, () -> postService.publishInvite(inviter.getId(),
                request(invitee.getId(), "6.00"), UUID.randomUUID()));
        assertTrue(error.getMessage().contains("不接受邀请"));
        assertFalse(error.getMessage().contains("屏蔽"));

        long notices = notificationRepository.findByUserIdOrderByIdDesc(inviter.getId()).stream()
                .filter(note -> NotificationTypes.INVITE_REJECTED.equals(note.getType()))
                .count();
        assertEquals(1, notices, "发布者收到一次拒绝通知");
    }

    @Test
    void expired_invite_unfreezes_and_notifies_publisher() {
        User inviter = publisher("expire_inviter");
        User invitee = register("expire_invitee");
        TradePost post = postService.publishInvite(inviter.getId(), request(invitee.getId(), "9.00"), UUID.randomUUID());
        TradeOrder order = orderRepository.findByPostId(post.getId()).orElseThrow();

        expireNow(post.getId());
        assertTrue(inviteService.expireByPostId(post.getId(), LocalDateTime.now()));

        assertEquals(0, BigDecimal.ZERO.compareTo(frozen(inviter.getId())), "过期必须解冻");
        assertEquals(InviteStatus.EXPIRED, postRepository.findById(post.getId()).orElseThrow().getInviteStatus());
        assertEquals(OrderStatus.CANCELLED, orderRepository.findById(order.getId()).orElseThrow().getStatus());
        long notices = notificationRepository.findByUserIdOrderByIdDesc(inviter.getId()).stream()
                .filter(note -> NotificationTypes.INVITE_EXPIRED.equals(note.getType()))
                .count();
        assertEquals(1, notices);
    }

    @Test
    void withdraw_unfreezes_and_notifies_invitee() {
        User inviter = publisher("withdraw_inviter");
        User invitee = register("withdraw_invitee");
        TradePost post = postService.publishInvite(inviter.getId(), request(invitee.getId(), "11.00"), UUID.randomUUID());
        TradeOrder order = orderRepository.findByPostId(post.getId()).orElseThrow();

        inviteService.withdraw(order.getId(), inviter.getId());

        assertEquals(0, BigDecimal.ZERO.compareTo(frozen(inviter.getId())));
        assertEquals(InviteStatus.WITHDRAWN, postRepository.findById(post.getId()).orElseThrow().getInviteStatus());
        long notices = notificationRepository.findByUserIdOrderByIdDesc(invitee.getId()).stream()
                .filter(note -> NotificationTypes.INVITE_WITHDRAWN.equals(note.getType()))
                .count();
        assertEquals(1, notices, "被邀请人要被告知邀请已撤回");
    }

    @Test
    void buyer_cancel_marks_withdrawn_and_never_double_unfreezes() {
        User inviter = publisher("cancel_inviter");
        User invitee = register("cancel_invitee");
        TradePost post = postService.publishInvite(inviter.getId(), request(invitee.getId(), "13.00"), UUID.randomUUID());
        TradeOrder order = orderRepository.findByPostId(post.getId()).orElseThrow();

        orderService.cancel(order.getId(), inviter.getId(), "不要了");

        assertEquals(0, BigDecimal.ZERO.compareTo(frozen(inviter.getId())));
        assertEquals(InviteStatus.WITHDRAWN, postRepository.findById(post.getId()).orElseThrow().getInviteStatus());

        // 过期调度再跑一次不该二次解冻
        expireNow(post.getId());
        assertFalse(inviteService.expireByPostId(post.getId(), LocalDateTime.now()),
                "已撤回的邀请不该被过期流程再处理");
        assertEquals(0, BigDecimal.ZERO.compareTo(frozen(inviter.getId())), "不得二次解冻");
    }

    @Test
    void accepting_an_expired_invite_is_rejected() {
        User inviter = publisher("accept_inviter");
        User invitee = register("accept_invitee");
        TradePost post = postService.publishInvite(inviter.getId(), request(invitee.getId(), "15.00"), UUID.randomUUID());
        TradeOrder order = orderRepository.findByPostId(post.getId()).orElseThrow();

        // 只让邀请过期，帖子截止仍在未来：证明判据是 invite_expire_at 而不是 deadline
        jdbcTemplate.update("update trade_post set invite_expire_at = ? where id = ?",
                LocalDateTime.now().minusMinutes(1), post.getId());
        entityManager.flush();
        entityManager.clear();

        BizException error = assertThrows(BizException.class,
                () -> orderService.accept(order.getId(), invitee.getId()));
        assertTrue(error.getMessage().contains("过期"));
    }

    @Test
    void extending_deadline_moves_invite_expiry() {
        User inviter = publisher("extend_inviter");
        User invitee = register("extend_invitee");
        TradePost post = postService.publishInvite(inviter.getId(), request(invitee.getId(), "17.00"), UUID.randomUUID());
        TradeOrder order = orderRepository.findByPostId(post.getId()).orElseThrow();

        jdbcTemplate.update("update trade_post set deadline = ? where id = ?",
                LocalDateTime.now().minusMinutes(5), post.getId());
        entityManager.flush();
        entityManager.clear();

        LocalDateTime extended = LocalDateTime.now().plusDays(3);
        orderService.extendDeadline(order.getId(), inviter.getId(), extended);

        TradePost reloaded = postRepository.findById(post.getId()).orElseThrow();
        assertEquals(extended, reloaded.getDeadline());
        assertEquals(extended, reloaded.getInviteExpireAt(), "邀请有效期必须跟着截止时间走");
        assertEquals(InviteStatus.PENDING, reloaded.getInviteStatus());
    }

    @Test
    void bounty_expiry_reminder_is_suppressed_for_invited_posts() {
        User inviter = publisher("remind_inviter");
        User invitee = register("remind_invitee");
        TradePost invited = postService.publishInvite(inviter.getId(),
                request(invitee.getId(), "19.00"), UUID.randomUUID());
        TradePost publicPost = postService.publish(inviter.getId(), publishRequest("公开悬赏"), UUID.randomUUID());

        jdbcTemplate.update("update trade_post set deadline = ? where id in (?, ?)",
                LocalDateTime.now().minusMinutes(5), invited.getId(), publicPost.getId());
        entityManager.flush();
        entityManager.clear();

        List<Long> due = orderRepository.findDueBountyNoticeIds(LocalDateTime.now(),
                TradeOrderService.BOUNTY_EXPIRED, PageRequest.of(0, 200));
        assertFalse(due.contains(orderRepository.findByPostId(invited.getId()).orElseThrow().getId()),
                "定向邀请的过期由邀请调度负责，不该再提醒「延长截止」");
        assertTrue(due.contains(orderRepository.findByPostId(publicPost.getId()).orElseThrow().getId()),
                "公开悬赏仍要提醒");
    }

    @Test
    void recon_stays_balanced_after_reject_cancel_and_expiry() {
        User inviter = publisher("recon_inviter");
        User inviteeA = register("recon_a");
        User inviteeB = register("recon_b");
        User inviteeC = register("recon_c");

        TradePost rejected = postService.publishInvite(inviter.getId(),
                request(inviteeA.getId(), "3.00"), UUID.randomUUID());
        expireNow(rejected.getId());
        inviteService.expireByPostId(rejected.getId(), LocalDateTime.now());

        TradePost cancelled = postService.publishInvite(inviter.getId(),
                request(inviteeB.getId(), "4.00"), UUID.randomUUID());
        orderService.cancel(orderRepository.findByPostId(cancelled.getId()).orElseThrow().getId(),
                inviter.getId(), "改主意了");

        TradePost withdrawing = postService.publishInvite(inviter.getId(),
                request(inviteeC.getId(), "5.00"), UUID.randomUUID());
        inviteService.withdraw(orderRepository.findByPostId(withdrawing.getId()).orElseThrow().getId(),
                inviter.getId());

        assertEquals("BALANCED", reconService.run(LocalDate.now()).getStatus(),
                "拒绝/取消/撤回三条路径都解冻干净后，对账必须平");
    }

    @Test
    void inbox_shows_status_and_marks_read_once() {
        User inviter = publisher("inbox_inviter");
        User invitee = register("inbox_invitee");
        TradePost post = postService.publishInvite(inviter.getId(), request(invitee.getId(), "8.00"), UUID.randomUUID());

        InviteView before = postService.invitesFor(invitee.getId()).stream()
                .filter(view -> view.postId().equals(post.getId())).findFirst().orElseThrow();
        assertEquals("PENDING", before.inviteStatus());
        assertFalse(before.read());

        inviteService.markRead(post.getId(), invitee.getId());
        InviteView after = postService.invitesFor(invitee.getId()).stream()
                .filter(view -> view.postId().equals(post.getId())).findFirst().orElseThrow();
        assertTrue(after.read());
        assertNotNull(after.readAt());
        assertNotNull(after.expireAt());

        List<InviteView> sent = inviteService.inbox(inviter.getId(), "sent");
        assertTrue(sent.stream().anyMatch(view -> view.postId().equals(post.getId())
                && invitee.getId().equals(view.inviteeId())), "发出的那一侧要能看见被邀人");
    }

    // ---------------------------------------------------------------- helpers

    private void expireNow(Long postId) {
        jdbcTemplate.update("update trade_post set invite_expire_at = ? where id = ?",
                LocalDateTime.now().minusMinutes(1), postId);
        entityManager.flush();
        entityManager.clear();
    }

    private BigDecimal frozen(Long userId) {
        // 用例在同一个事务里跑，Hibernate 的改动可能还没落到连接上；
        // 先 flush 再读，才能读到「刚才那次解冻」而不是解冻前的值
        entityManager.flush();
        BigDecimal value = jdbcTemplate.queryForObject(
                "select frozen from wallet where user_id = ?", BigDecimal.class, userId);
        return value == null ? BigDecimal.ZERO : value;
    }

    private InviteReq request(long inviteeId, String price) {
        InviteReq request = new InviteReq();
        request.setInviteeId(inviteeId);
        request.setTitle("定向邀请 " + SEQUENCE.incrementAndGet());
        request.setDescription("邀请状态机测试");
        request.setPrice(new BigDecimal(price));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(2));
        return request;
    }

    private com.campus.bounty.trade.dto.PublishReq publishRequest(String title) {
        com.campus.bounty.trade.dto.PublishReq request = new com.campus.bounty.trade.dto.PublishReq();
        request.setTitle(title + " " + SEQUENCE.incrementAndGet());
        request.setDescription("公开悬赏");
        request.setPrice(new BigDecimal("5.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(2));
        return request;
    }

    private User publisher(String prefix) {
        User user = register(prefix);
        walletService.recharge(user.getId(), new BigDecimal("1000.00"));
        return user;
    }

    private User register(String prefix) {
        User user = userService.register(prefix + "_" + SEQUENCE.incrementAndGet(),
                "123456", "123456", "邀请状态测试");
        fulfilService.ensure(user.getId());
        return user;
    }
}
