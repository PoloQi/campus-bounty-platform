package com.campus.bounty.support;

import com.campus.bounty.common.BizException;
import com.campus.bounty.credit.FulfilService;
import com.campus.bounty.credit.TakerBoardService;
import com.campus.bounty.credit.UserCreditRepository;
import com.campus.bounty.credit.dto.TakerRowView;
import com.campus.bounty.dispute.CaseStatus;
import com.campus.bounty.dispute.CaseType;
import com.campus.bounty.dispute.DamageLevel;
import com.campus.bounty.dispute.DisputeCase;
import com.campus.bounty.dispute.DisputeCaseRepository;
import com.campus.bounty.dispute.DisputeCaseService;
import com.campus.bounty.dispute.JuryInviteRepository;
import com.campus.bounty.dispute.JuryInviteStatus;
import com.campus.bounty.dispute.JuryService;
import com.campus.bounty.dispute.PartyRole;
import com.campus.bounty.dispute.ReasonCode;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
import com.campus.bounty.notification.Notification;
import com.campus.bounty.notification.NotificationRepository;
import com.campus.bounty.notification.NotificationTypes;
import com.campus.bounty.search.SearchService;
import com.campus.bounty.search.dto.SearchPageView;
import com.campus.bounty.subscription.SubscriptionService;
import com.campus.bounty.trade.DeliveryService;
import com.campus.bounty.trade.InviteService;
import com.campus.bounty.trade.InviteStatus;
import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.PostType;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.trade.TradeOrderService;
import com.campus.bounty.trade.TradePost;
import com.campus.bounty.trade.TradePostRepository;
import com.campus.bounty.trade.TradePostService;
import com.campus.bounty.trade.dto.DeliverReq;
import com.campus.bounty.trade.dto.DeliveryVerifyView;
import com.campus.bounty.trade.dto.HallPageView;
import com.campus.bounty.trade.dto.InviteReq;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Sprint 7 验收矩阵（执行计划第八节）。
 *
 * <p>这里不重复各用例类的全部细节，而是把每个验收编号的**判定标准**各跑一遍，
 * 让「验收矩阵」这一节本身可以被机器复核；更细的边界仍由
 * {@code JuryLadderTest}、{@code HallPagingTest}、{@code SearchDatabaseTest}、
 * {@code SubscriptionNotifyTest}、{@code TakerBoardEntryTest}、{@code InviteStateTest}、
 * {@code DeliveryDigestVerifyTest} 覆盖。
 */
@SpringBootTest(properties =
        "spring.datasource.url=jdbc:h2:mem:s7_matrix;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@ActiveProfiles("test")
@Transactional
class S7AcceptanceMatrixTest {
    private static final AtomicLong SEQUENCE = new AtomicLong();

    @Autowired JuryService juryService;
    @Autowired JuryInviteRepository juryInviteRepository;
    @Autowired DisputeCaseService caseService;
    @Autowired DisputeCaseRepository caseRepository;
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired TradePostRepository postRepository;
    @Autowired InviteService inviteService;
    @Autowired SubscriptionService subscriptionService;
    @Autowired SearchService searchService;
    @Autowired TakerBoardService takerBoardService;
    @Autowired DeliveryService deliveryService;
    @Autowired NotificationRepository notificationRepository;
    @Autowired UserCreditRepository creditRepository;
    @Autowired UserService userService;
    @Autowired UserRepository userRepository;
    @Autowired WalletService walletService;
    @Autowired FulfilService fulfilService;
    @Autowired JdbcTemplate jdbcTemplate;
    @PersistenceContext EntityManager entityManager;

    // ---------------------------------------------------------------- O-1 陪审递补

    @Test
    void o1_ladder_invites_then_escalates_without_credit_penalty() {
        User buyer = register("m1_buyer");
        User seller = register("m1_seller");
        List<User> jurors = jurors(8);
        DisputeCase dispute = openVoting(buyer, seller);

        shiftTo(dispute.getId(), 25);
        juryService.sweepVoting(dispute.getId(), LocalDateTime.now());
        assertEquals(5, juryInviteRepository.countByCaseIdAndStatus(dispute.getId(), JuryInviteStatus.PENDING),
                "O-1.1：24h 后应发 5 条邀请");

        // O-1.5：邀请不产生评审事实或扣分
        for (var invite : juryInviteRepository.findByCaseIdOrderByIdAsc(dispute.getId())) {
            long events = jdbcTemplate.queryForObject("""
                    select count(*) from t_credit_event where user_id = ?
                      and event_type in ('JURY','JURY_AGREE')
                    """, Long.class, invite.getJurorId());
            assertEquals(0, events);
        }

        shiftTo(dispute.getId(), 49);
        juryService.sweepVoting(dispute.getId(), LocalDateTime.now());
        DisputeCase escalated = caseRepository.findById(dispute.getId()).orElseThrow();
        assertEquals(CaseStatus.ESCALATED, escalated.getStatus(), "O-1.4：48h 无票升级");
        assertEquals(0, juryInviteRepository.countByCaseIdAndStatus(dispute.getId(), JuryInviteStatus.PENDING),
                "升级时待回应邀请必须作废");
        assertTrue(jurors.size() >= 8);
    }

    @Test
    void o1_single_side_three_votes_settles_and_two_one_does_not() {
        User buyer = register("m1b_buyer");
        User seller = register("m1b_seller");
        List<User> jurors = jurors(8);
        DisputeCase split = openVoting(buyer, seller);
        juryService.vote(split.getId(), jurors.get(0).getId(), PartyRole.BUYER, "理由一");
        juryService.vote(split.getId(), jurors.get(1).getId(), PartyRole.BUYER, "理由二");
        juryService.vote(split.getId(), jurors.get(2).getId(), PartyRole.SELLER, "理由三");
        assertEquals(CaseStatus.VOTING, caseRepository.findById(split.getId()).orElseThrow().getStatus(),
                "O-1.3：2:1 不定案");

        DisputeCase settled = openVoting(buyer, seller);
        for (int index = 0; index < 3; index++) {
            juryService.vote(settled.getId(), jurors.get(index).getId(), PartyRole.BUYER, "理由 " + index);
        }
        assertEquals(CaseStatus.VERDICT, caseRepository.findById(settled.getId()).orElseThrow().getStatus(),
                "O-1.3：单边 3 票立即定案");
    }

    // ---------------------------------------------------------------- O-3 大厅分页

    @Test
    void o3_hall_pages_without_gaps_and_hides_invited_posts() {
        String token = "m3" + System.nanoTime();
        User publisher = publisher("m3_pub");
        List<Long> ids = new ArrayList<>();
        for (int index = 0; index < 9; index++) {
            ids.add(publish(publisher, token + " 悬赏 " + index, "跑腿", "5.00").getId());
        }
        User invitee = register("m3_invitee");
        TradePost invited = postService.publishInvite(publisher.getId(),
                invite(invitee.getId(), token + " 定向"), UUID.randomUUID());

        List<Long> walked = new ArrayList<>();
        String cursor = null;
        do {
            HallPageView page = postService.hallPage(PostType.BOUNTY, null, token, null, null, "rank", cursor, 4);
            page.items().forEach(item -> walked.add(item.getId()));
            cursor = page.nextCursor();
        } while (cursor != null);

        assertEquals(9, walked.size(), "O-3.1：9 条逐页取完一条不漏");
        assertEquals(9, new HashSet<>(walked).size(), "O-3.1：不得重复");
        assertFalse(walked.contains(invited.getId()), "O-3.4：定向帖任何页都不出现");
    }

    @Test
    void o3_new_post_after_first_page_does_not_shift_later_pages() {
        String token = "m3b" + System.nanoTime();
        User publisher = publisher("m3b_pub");
        for (int index = 0; index < 6; index++) {
            publish(publisher, token + " 悬赏 " + index, "跑腿", "5.00");
        }
        HallPageView first = postService.hallPage(PostType.BOUNTY, null, token, null, null, "rank", null, 3);
        TradePost fresh = publish(publisher, token + " 新发", "跑腿", "5.00");

        List<Long> rest = new ArrayList<>();
        String cursor = first.nextCursor();
        while (cursor != null) {
            HallPageView page = postService.hallPage(PostType.BOUNTY, null, token, null, null, "rank", cursor, 3);
            page.items().forEach(item -> rest.add(item.getId()));
            cursor = page.nextCursor();
        }
        assertFalse(rest.contains(fresh.getId()), "O-3.2：首屏之后的新帖不插进后续页");
    }

    // ---------------------------------------------------------------- O-4 搜索

    @Test
    void o4_search_is_bounded_and_blank_is_empty() {
        User author = register("m4_author");
        String token = "m4" + System.nanoTime();
        List<Object[]> batch = new ArrayList<>();
        for (int index = 0; index < 300; index++) {
            batch.add(new Object[]{author.getId(), token + " 第 " + index + " 条",
                    "VISIBLE", LocalDateTime.now()});
        }
        jdbcTemplate.batchUpdate("""
                insert into t_post (author_id, content, like_count, favorite_count, hot_score, status, created_at)
                values (?, ?, 0, 0, 0, ?, ?)
                """, batch);

        SearchPageView page = searchService.search(token, "relevance", 20, null, null);
        assertEquals(20, page.posts().items().size(), "O-4.1：单次返回受 size 限制");
        assertTrue(page.posts().hasMore());

        SearchPageView blank = searchService.search("   ", null, 20, null, null);
        assertTrue(blank.empty(), "O-4.4：空关键词是空搜索，不是全量");
        assertTrue(blank.posts().items().isEmpty());
    }

    @Test
    void o4_title_keyword_is_found() {
        User author = publisher("m4_title");
        String token = "m4t" + System.nanoTime();
        TradePost post = publish(author, token + " 代取快递", "跑腿", "5.00");

        SearchPageView page = searchService.search(token, null, 10, null, null);
        assertTrue(page.tradePosts().items().stream().anyMatch(item -> item.getId().equals(post.getId())),
                "O-4.2：标题关键词可搜到");
    }

    // ---------------------------------------------------------------- O-5 订阅

    @Test
    void o5_matching_pushes_and_non_matching_is_silent() {
        User subscriber = register("m5_sub");
        User publisher = publisher("m5_pub");
        subscriptionService.create(subscriber.getId(), "快递", "跑腿", null);

        TradePost matched = publish(publisher, "代取快递", "跑腿", "5.00");
        publish(publisher, "做一张海报", "设计制作", "9.00");

        List<Notification> notices = matches(subscriber.getId());
        assertEquals(1, notices.size(), "O-5.1 / O-5.2：命中推一条、不命中完全静默");
        assertEquals(matched.getId(), notices.get(0).getRefId());
    }

    @Test
    void o5_unsubscribed_and_invited_posts_are_silent() {
        User subscriber = register("m5b_sub");
        User publisher = publisher("m5b_pub");
        subscriptionService.create(subscriber.getId(), null, "跑腿", null);
        subscriptionService.delete(subscriber.getId(), subscriptionService.mine(subscriber.getId()).get(0).id());
        publish(publisher, "跑腿单", "跑腿", "5.00");
        assertTrue(matches(subscriber.getId()).isEmpty(), "O-5.4：退订后不推");

        User other = register("m5b_other");
        subscriptionService.create(other.getId(), null, "跑腿", null);
        postService.publishInvite(publisher.getId(), invite(other.getId(), "定向跑腿"), UUID.randomUUID());
        assertTrue(matches(other.getId()).isEmpty(), "O-5.4：定向帖不进订阅");
    }

    // ---------------------------------------------------------------- O-6 达人榜

    @Test
    void o6_board_filters_by_category_and_never_exposes_identity() {
        User runner = taker("m6_runner", "12.0", "校园跑腿");
        User designer = taker("m6_designer", "12.0", "设计制作");

        List<TakerRowView> runners = takerBoardService.board("校园跑腿");
        assertTrue(runners.stream().anyMatch(row -> row.userId().equals(runner.getId())), "O-6.1");
        assertFalse(runners.stream().anyMatch(row -> row.userId().equals(designer.getId())), "O-6.1");

        for (var component : TakerRowView.class.getRecordComponents()) {
            assertFalse(Set.of("username", "contact", "address", "college", "major", "grade",
                            "studentNo", "email", "phone").contains(component.getName()),
                    "O-6.4：榜单 DTO 不得含身份字段 " + component.getName());
        }
    }

    // ---------------------------------------------------------------- O-7 邀请

    @Test
    void o7_quota_reject_block_and_expiry_unfreeze_once() {
        User inviter = publisher("m7_inviter");
        List<User> invitees = new ArrayList<>();
        for (int index = 0; index < 5; index++) {
            User invitee = register("m7_invitee_" + index);
            invitees.add(invitee);
            postService.publishInvite(inviter.getId(), invite(invitee.getId(), "邀请 " + index), UUID.randomUUID());
        }
        User extra = register("m7_extra");
        BizException quota = assertThrows(BizException.class,
                () -> postService.publishInvite(inviter.getId(), invite(extra.getId(), "超额"), UUID.randomUUID()));
        assertTrue(quota.getMessage().contains("上限"), "O-7.1：超配额要提示剩余额度");

        // 过期解冻：解冻后冻结额归零，且再跑一次不会二次解冻
        User target = invitees.get(0);
        TradePost post = postRepository.findByInvitedSellerIdOrderByIdDesc(target.getId()).get(0);
        jdbcTemplate.update("update trade_post set invite_expire_at = ? where id = ?",
                LocalDateTime.now().minusMinutes(1), post.getId());
        entityManager.flush();
        entityManager.clear();
        assertTrue(inviteService.expireByPostId(post.getId(), LocalDateTime.now()), "O-7.4");
        assertFalse(inviteService.expireByPostId(post.getId(), LocalDateTime.now()), "O-7.4：重复处理返回 false");
        assertEquals(InviteStatus.EXPIRED, postRepository.findById(post.getId()).orElseThrow().getInviteStatus());

        // 拒绝 + 屏蔽
        User blocked = invitees.get(1);
        TradePost rejectedPost = postRepository.findByInvitedSellerIdOrderByIdDesc(blocked.getId()).get(0);
        inviteService.reject(orderOf(rejectedPost).getId(), blocked.getId(), true);
        assertThrows(BizException.class,
                () -> postService.publishInvite(inviter.getId(), invite(blocked.getId(), "再邀"), UUID.randomUUID()),
                "O-7.3：屏蔽后不可再邀");
    }

    // ---------------------------------------------------------------- O-8 凭证

    @Test
    void o8_delivery_verifies_and_detects_tampering() {
        TradeOrder order = deliveredOrder();
        assertEquals(DeliveryVerifyView.CONSISTENT, deliveryService.verify(order.getId()).status(), "O-8.1");

        jdbcTemplate.update("update t_delivery set note = concat(note, '!') where order_id = ?", order.getId());
        entityManager.flush();
        entityManager.clear();
        DeliveryVerifyView tampered = deliveryService.verify(order.getId());
        assertEquals(DeliveryVerifyView.MISMATCH, tampered.status(), "O-8.2");
        assertFalse(tampered.matches());

        jdbcTemplate.update("update t_delivery set digest = null where order_id = ?", order.getId());
        entityManager.flush();
        entityManager.clear();
        assertEquals(DeliveryVerifyView.NO_DIGEST, deliveryService.verify(order.getId()).status(), "O-8.4");
    }

    // ---------------------------------------------------------------- O-9 文档同源

    @Test
    void o9_route_audit_reports_no_difference() {
        Path script = Path.of("..", "scripts", "docs", "route_audit.py");
        Assumptions.assumeTrue(script.toFile().exists(), "找不到路由审计脚本");
        int exit;
        String output;
        try {
            // 子进程的 cwd 是仓库根，脚本必须用绝对路径传，否则「相对模块目录」会少一层
            Process process = new ProcessBuilder("python", script.toAbsolutePath().toString())
                    .directory(Path.of("..").toFile())
                    .redirectErrorStream(true)
                    .start();
            output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(process.waitFor(120, TimeUnit.SECONDS), "路由审计脚本超时");
            exit = process.exitValue();
        } catch (IOException missingPython) {
            Assumptions.assumeTrue(false, "本机没有 python，跳过路由审计（CI 中仍需执行）");
            return;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
        assertEquals(0, exit, "O-9.1：路由清单与文档差集必须为空\n" + output);
    }

    // ---------------------------------------------------------------- helpers

    private List<Notification> matches(Long userId) {
        return notificationRepository.findByUserIdOrderByIdDesc(userId).stream()
                .filter(note -> NotificationTypes.BOUNTY_MATCH.equals(note.getType()))
                .toList();
    }

    private DisputeCase openVoting(User buyer, User seller) {
        walletService.recharge(buyer.getId(), new BigDecimal("1000.00"));
        TradeOrder order = publishAndAccept(buyer, seller, "验收矩阵案件 " + SEQUENCE.incrementAndGet());
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "交付与约定不符"));
        juryService.openVoting(dispute.getId());
        return caseRepository.findById(dispute.getId()).orElseThrow();
    }

    private TradeOrder publishAndAccept(User buyer, User seller, String title) {
        TradePost post = publish(buyer, title, "跑腿", "5.00");
        TradeOrder pending = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        return orderService.accept(pending.getId(), seller.getId());
    }

    private TradeOrder deliveredOrder() {
        User buyer = publisher("m8_buyer");
        User seller = register("m8_seller");
        TradeOrder order = publishAndAccept(buyer, seller, "凭证验收 " + SEQUENCE.incrementAndGet());
        return orderService.deliver(order.getId(), seller.getId(),
                new DeliverReq("验收矩阵：已完成", List.of("/uploads/matrix.png")));
    }

    private TradeOrder orderOf(TradePost post) {
        return orderRepository.findByPostId(post.getId()).orElseThrow();
    }

    /** 把案件平移到「开审后第 N 小时」，窗口固定 48h */
    private void shiftTo(Long caseId, int sinceStartHours) {
        entityManager.flush();
        LocalDateTime start = LocalDateTime.now().minusHours(sinceStartHours);
        jdbcTemplate.update("update t_dispute_case set voting_started_at = ?, vote_deadline = ? where id = ?",
                start, start.plusHours(48), caseId);
        entityManager.clear();
    }

    private List<User> jurors(int count) {
        List<User> created = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            created.add(createJuror("m1_juror_" + index));
        }
        return created;
    }

    private User createJuror(String prefix) {
        User juror = register(prefix);
        LocalDateTime now = LocalDateTime.now();
        for (int index = 0; index < 3; index++) {
            jdbcTemplate.update("""
                    insert into trade_order (post_id, buyer_id, seller_id, amount, status,
                                             cancel_penalty, refunded_amount, created_at, updated_at)
                    values (?, ?, ?, ?, 'COMPLETED', 0.00, 0.00, ?, ?)
                    """, -1L, juror.getId(), admin().getId(), new BigDecimal("1.00"), now, now);
        }
        return juror;
    }

    private User taker(String prefix, String fulfil, String category) {
        User user = register(prefix);
        jdbcTemplate.update("""
                update t_user_credit set credit_score = ?, review_count = ?, orders_completed = ?,
                                         fulfil_points = ?
                where user_id = ?
                """, new BigDecimal("5.00"), 10, 10, new BigDecimal(fulfil), user.getId());
        LocalDateTime now = LocalDateTime.now();
        jdbcTemplate.update("""
                insert into trade_post (publisher_id, type, title, description, price, category, status, created_at)
                values (?, 'BOUNTY', ?, ?, ?, ?, 'CLOSED', ?)
                """, user.getId(), "达人榜分类演示 " + SEQUENCE.incrementAndGet(), "演示",
                new BigDecimal("5.00"), category, now);
        Long postId = jdbcTemplate.queryForObject("select max(id) from trade_post", Long.class);
        jdbcTemplate.update("""
                insert into trade_order (post_id, buyer_id, seller_id, amount, status,
                                         cancel_penalty, refunded_amount, created_at, updated_at, confirmed_at)
                values (?, ?, ?, ?, 'COMPLETED', 0.00, 0.00, ?, ?, ?)
                """, postId, admin().getId(), user.getId(), new BigDecimal("5.00"), now, now, now);
        return user;
    }

    private TradePost publish(User publisher, String title, String category, String price) {
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("验收矩阵描述");
        request.setPrice(new BigDecimal(price));
        request.setCategory(category);
        request.setDeadline(LocalDateTime.now().plusDays(2));
        return postService.publish(publisher.getId(), request, UUID.randomUUID());
    }

    private InviteReq invite(Long inviteeId, String title) {
        InviteReq request = new InviteReq();
        request.setInviteeId(inviteeId);
        request.setTitle(title);
        request.setDescription("验收矩阵：定向邀请");
        request.setPrice(new BigDecimal("5.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(2));
        return request;
    }

    private User publisher(String prefix) {
        User user = register(prefix);
        walletService.recharge(user.getId(), new BigDecimal("2000.00"));
        return user;
    }

    private User admin() {
        return userRepository.findByUsername("admin").orElseThrow();
    }

    private User register(String prefix) {
        User user = userService.register(prefix + "_" + SEQUENCE.incrementAndGet(),
                "123456", "123456", "验收矩阵");
        fulfilService.ensure(user.getId());
        return user;
    }
}
