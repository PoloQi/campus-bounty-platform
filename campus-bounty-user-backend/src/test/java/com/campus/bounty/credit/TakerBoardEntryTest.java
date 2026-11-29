package com.campus.bounty.credit;

import com.campus.bounty.common.BizException;
import com.campus.bounty.credit.dto.TakerRowView;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.trade.TradePostService;
import com.campus.bounty.trade.dto.InviteReq;
import com.campus.bounty.trade.dto.InviteView;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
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
 * 达人榜从荣誉墙变入口（O-6）。
 *
 * <p>断言分三层：分类筛选只出做过该分类的人、满员的人不可邀且后端仍拒绝、
 * 榜上发起的邀请确实落进被邀请人的收件箱。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class TakerBoardEntryTest {
    private static final AtomicLong SEQUENCE = new AtomicLong();

    @Autowired TakerBoardService boardService;
    @Autowired UserCreditRepository creditRepository;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired TradePostService postService;
    @Autowired UserService userService;
    @Autowired com.campus.bounty.user.UserRepository userRepository;
    @Autowired FulfilService fulfilService;
    @Autowired WalletService walletService;
    @Autowired JdbcTemplate jdbcTemplate;

    @Test
    void category_filter_only_returns_takers_with_that_category() {
        User runner = taker("entry_runner", "12.0", "5.00");
        completedOrder(runner, "校园跑腿");
        User designer = taker("entry_designer", "12.0", "5.00");
        completedOrder(designer, "设计制作");

        List<TakerRowView> runners = board("校园跑腿");

        assertTrue(runners.stream().anyMatch(row -> row.userId().equals(runner.getId())));
        assertFalse(runners.stream().anyMatch(row -> row.userId().equals(designer.getId())),
                "没做过该分类的人不该出现在筛选结果里");
        TakerRowView row = runners.stream().filter(item -> item.userId().equals(runner.getId()))
                .findFirst().orElseThrow();
        assertEquals("校园跑腿", row.categories().get(0), "筛选项必须排在擅长分类首位");
    }

    @Test
    void full_capacity_taker_is_not_invitable() {
        User busy = taker("entry_busy", "12.0", "5.00");
        completedOrder(busy, "校园跑腿");
        // EXCELLENT 档并发上限 5：塞满 5 单在途
        for (int index = 0; index < 5; index++) {
            inFlightOrder(busy, "校园跑腿");
        }

        TakerRowView row = board(null).stream()
                .filter(item -> item.userId().equals(busy.getId()))
                .findFirst().orElseThrow();

        assertEquals(5, row.activeOrders());
        assertEquals(5, row.concurrentLimit());
        assertFalse(row.invitable(), "接满的人不该显示可邀");
    }

    @Test
    void backend_rejects_invite_even_if_frontend_allows() {
        User busy = taker("entry_reject", "12.0", "5.00");
        completedOrder(busy, "校园跑腿");
        for (int index = 0; index < 5; index++) {
            inFlightOrder(busy, "校园跑腿");
        }
        User inviter = publisher("entry_inviter");

        InviteReq request = invite(busy.getId());
        assertThrows(BizException.class,
                () -> postService.publishInvite(inviter.getId(), request, UUID.randomUUID()),
                "前端只是提示，后端必须独立拒绝");
    }

    @Test
    void board_invite_lands_in_invitee_inbox() {
        User taker = taker("entry_inbox", "12.0", "5.00");
        completedOrder(taker, "校园跑腿");
        User inviter = publisher("entry_inbox_inviter");

        InviteReq request = invite(taker.getId());
        var post = postService.publishInvite(inviter.getId(), request, UUID.randomUUID());

        List<InviteView> inbox = postService.invitesFor(taker.getId());
        assertTrue(inbox.stream().anyMatch(view -> view.postId().equals(post.getId())),
                "榜上发起的邀请必须出现在收件箱");
    }

    @Test
    void last_active_is_derived_from_seller_orders() {
        User taker = taker("entry_active", "12.0", "5.00");
        LocalDateTime lastWeek = LocalDateTime.now().minusDays(7);
        jdbcTemplate.update("""
                insert into trade_order (post_id, buyer_id, seller_id, amount, status,
                                         cancel_penalty, refunded_amount, created_at, updated_at,
                                         confirmed_at)
                values (?, ?, ?, ?, 'COMPLETED', 0.00, 0.00, ?, ?, ?)
                """, -1L, admin().getId(), taker.getId(), new BigDecimal("5.00"),
                lastWeek, lastWeek, lastWeek);

        TakerRowView row = board(null).stream()
                .filter(item -> item.userId().equals(taker.getId()))
                .findFirst().orElseThrow();

        assertNotNull(row.lastActiveAt(), "最近活跃要由订单派生，不能是空");
        assertTrue(row.lastActiveAt().isBefore(LocalDateTime.now().minusDays(6)),
                "派生值应与订单更新时间一致");
    }

    @Test
    void recent_completed_counts_only_last_thirty_days() {
        User taker = taker("entry_recent", "12.0", "5.00");
        LocalDateTime now = LocalDateTime.now();
        jdbcTemplate.update("""
                insert into trade_order (post_id, buyer_id, seller_id, amount, status,
                                         cancel_penalty, refunded_amount, created_at, updated_at,
                                         confirmed_at)
                values (?, ?, ?, ?, 'COMPLETED', 0.00, 0.00, ?, ?, ?)
                """, -1L, admin().getId(), taker.getId(), new BigDecimal("5.00"),
                now.minusDays(2), now.minusDays(2), now.minusDays(2));

        TakerRowView row = board(null).stream()
                .filter(item -> item.userId().equals(taker.getId()))
                .findFirst().orElseThrow();
        assertEquals(1, row.recentCompleted30d());
    }

    // ---------------------------------------------------------------- helpers

    private List<TakerRowView> board(String category) {
        return boardService.board(category);
    }

    private InviteReq invite(Long inviteeId) {
        InviteReq request = new InviteReq();
        request.setInviteeId(inviteeId);
        request.setTitle("达人榜邀请 " + SEQUENCE.incrementAndGet());
        request.setDescription("从达人榜发起的定向邀请");
        request.setPrice(new BigDecimal("8.00"));
        request.setCategory("校园跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        return request;
    }

    /** 造一条「已完成、卖家是他」的订单，并带上分类 */
    private void completedOrder(User seller, String category) {
        long postId = insertPost(seller, category);
        LocalDateTime now = LocalDateTime.now();
        jdbcTemplate.update("""
                insert into trade_order (post_id, buyer_id, seller_id, amount, status,
                                         cancel_penalty, refunded_amount, created_at, updated_at,
                                         confirmed_at)
                values (?, ?, ?, ?, 'COMPLETED', 0.00, 0.00, ?, ?, ?)
                """, postId, admin().getId(), seller.getId(), new BigDecimal("5.00"), now, now, now);
    }

    private void inFlightOrder(User seller, String category) {
        long postId = insertPost(seller, category);
        LocalDateTime now = LocalDateTime.now();
        jdbcTemplate.update("""
                insert into trade_order (post_id, buyer_id, seller_id, amount, status,
                                         cancel_penalty, refunded_amount, created_at, updated_at)
                values (?, ?, ?, ?, 'IN_PROGRESS', 0.00, 0.00, ?, ?)
                """, postId, admin().getId(), seller.getId(), new BigDecimal("5.00"), now, now);
    }

    private long insertPost(User publisher, String category) {
        LocalDateTime now = LocalDateTime.now();
        jdbcTemplate.update("""
                insert into trade_post (publisher_id, type, title, description, price, category,
                                        status, created_at)
                values (?, 'BOUNTY', ?, ?, ?, ?, 'CLOSED', ?)
                """, publisher.getId(), "达人榜测试帖 " + SEQUENCE.incrementAndGet(), "测试",
                new BigDecimal("5.00"), category, now);
        return jdbcTemplate.queryForObject("select max(id) from trade_post", Long.class);
    }

    private User taker(String prefix, String fulfil, String score) {
        User user = register(prefix);
        jdbcTemplate.update("""
                update t_user_credit
                set credit_score = ?, review_count = ?, orders_completed = ?, fulfil_points = ?
                where user_id = ?
                """, new BigDecimal(score), 10, 10, new BigDecimal(fulfil), user.getId());
        return user;
    }

    private User publisher(String prefix) {
        User user = register(prefix);
        walletService.recharge(user.getId(), new BigDecimal("500.00"));
        return user;
    }

    private User admin() {
        return userRepository.findByUsername("admin").orElseThrow();
    }

    private User register(String prefix) {
        User user = userService.register(prefix + "_" + SEQUENCE.incrementAndGet(),
                "123456", "123456", "达人榜测试");
        fulfilService.ensure(user.getId());
        return user;
    }
}
