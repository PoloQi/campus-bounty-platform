package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;
import com.campus.bounty.credit.FulfilService;
import com.campus.bounty.trade.dto.HallFacetView;
import com.campus.bounty.trade.dto.HallPageView;
import com.campus.bounty.trade.dto.InviteReq;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 大厅 keyset 分页（O-3）。
 *
 * <p>每个用例用一条独有的标题词做命名空间：全量跑测试时，别的用例留下的帖子
 * 不该影响「翻到底是否等于全集」这种断言。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class HallPagingTest {
    private static final AtomicLong SEQUENCE = new AtomicLong();

    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired TradePostRepository postRepository;
    @Autowired UserService userService;
    @Autowired WalletService walletService;
    @Autowired FulfilService fulfilService;
    @Autowired JdbcTemplate jdbcTemplate;
    @PersistenceContext EntityManager entityManager;

    @Test
    void hall_pages_through_five_tiers_without_gaps_or_duplicates() {
        String token = token();
        // 五档各一个发布者，各发 6 条：最后一档（负履约分）按设计不进 rank 大厅
        Publisher excellent = publisher("excellent", "12.0", "跑腿", token, 6);
        Publisher good = publisher("good", "8.0", "设计制作", token, 6);
        Publisher limited = publisher("limited", "4.0", "学习辅导", token, 6);
        Publisher severe = publisher("severe", "1.0", "生活互助", token, 6);
        Publisher blocked = publisher("blocked", "-1.0", "其他", token, 6);

        List<Long> walked = walk(token, "rank", 5);

        assertEquals(walked.size(), new HashSet<>(walked).size(), "翻页不得重复");
        Set<Long> expected = new HashSet<>();
        expected.addAll(excellent.postIds());
        expected.addAll(good.postIds());
        expected.addAll(limited.postIds());
        expected.addAll(severe.postIds());
        assertEquals(expected, new HashSet<>(walked), "可见的 24 条必须一条不漏");
        assertTrue(blocked.postIds().stream().noneMatch(walked::contains),
                "负履约分的挂单不在 rank 大厅展示");
        // 档位前置：第一页全是最高档
        assertTrue(walked.subList(0, 6).containsAll(excellent.postIds()), "最高档必须排在最前");
    }

    @Test
    void time_sort_still_shows_every_tier_including_blocked() {
        String token = token();
        publisher("t_excellent", "12.0", "跑腿", token, 3);
        Publisher blocked = publisher("t_blocked", "-1.0", "其他", token, 3);

        List<Long> walked = walk(token, "time", 4);

        assertEquals(6, walked.size(), "time 排序是退路，负履约分也要看得到");
        assertTrue(walked.containsAll(blocked.postIds()));
    }

    @Test
    void accepting_an_order_mid_pagination_does_not_duplicate_or_skip() {
        String token = token();
        Publisher publisher = publisher("accept", "12.0", "跑腿", token, 12);
        User seller = register("accept_seller");

        List<Long> first = new ArrayList<>();
        String cursor = page(token, "rank", 4, null, first);
        assertNotNull(cursor);

        // 接掉一条尚未出现过的单：它退出大厅，但不应让后面的行错位
        Long accepted = publisher.postIds().get(0);
        orderService.accept(orderRepository.findByPostId(accepted).orElseThrow().getId(), seller.getId());

        List<Long> rest = new ArrayList<>();
        while (cursor != null) {
            cursor = page(token, "rank", 4, cursor, rest);
        }
        List<Long> all = new ArrayList<>(first);
        all.addAll(rest);

        assertEquals(all.size(), new HashSet<>(all).size(), "接单不得造成重复");
        assertFalse(all.contains(accepted), "已被接单的帖子不该再出现");
        long expected = publisher.postIds().stream().filter(id -> !id.equals(accepted)).count();
        assertEquals(expected, all.size(), "其余行一条不能少");
    }

    @Test
    void new_post_after_first_page_is_not_in_later_pages() {
        String token = token();
        Publisher publisher = publisher("snapshot", "12.0", "跑腿", token, 8);

        List<Long> first = new ArrayList<>();
        String cursor = page(token, "rank", 3, null, first);

        TradePost fresh = publish(publisher.user(), token + " 新发单");

        List<Long> rest = new ArrayList<>();
        while (cursor != null) {
            cursor = page(token, "rank", 3, cursor, rest);
        }
        assertFalse(rest.contains(fresh.getId()), "首屏之后新发的帖子不能插进后续页");
        assertEquals(publisher.postIds().size(), first.size() + rest.size(),
                "老帖必须能被翻完");
    }

    @Test
    void tier_change_mid_pagination_is_rejected_with_clear_message() {
        String token = token();
        Publisher publisher = publisher("tierchange", "12.0", "跑腿", token, 8);

        List<Long> first = new ArrayList<>();
        String cursor = page(token, "rank", 3, null, first);

        // 真实地改一次履约分：排序键变了，继续翻就会重复或漏项
        jdbcTemplate.update("update t_user_credit set fulfil_points = ?, updated_at = ? where user_id = ?",
                new BigDecimal("1.0"), LocalDateTime.now().plusSeconds(1), publisher.user().getId());
        entityManager.flush();
        entityManager.clear();

        BizException error = assertThrows(BizException.class,
                () -> page(token, "rank", 3, cursor, new ArrayList<>()));
        assertEquals("排序已更新，请重新翻页", error.getMessage());
    }

    @Test
    void cursor_is_opaque_and_bound_to_filters() {
        String token = token();
        Publisher publisher = publisher("cursor", "12.0", "跑腿", token, 6);

        List<Long> first = new ArrayList<>();
        String cursor = page(token, "rank", 3, null, first);
        assertNotNull(cursor);
        assertFalse(cursor.contains("rank"), "游标必须是 opaque 的编码，不能把排序方式写在外面");
        assertFalse(cursor.contains("|"));

        // 换筛选条件还用旧游标：必须拒绝，而不是拼出两套条件
        assertThrows(BizException.class, () -> postService.hallPage(PostType.BOUNTY, null,
                token + "别的词", null, null, "rank", cursor, 3));
        assertThrows(BizException.class, () -> postService.hallPage(PostType.BOUNTY, null,
                token, null, null, "time", cursor, 3));
        assertThrows(BizException.class, () -> postService.hallPage(PostType.BOUNTY, null,
                token, null, null, "rank", "not-a-cursor", 3));
        assertEquals(3, first.size());
        assertTrue(publisher.postIds().containsAll(first));
    }

    @Test
    void like_wildcards_are_treated_as_literal() {
        String token = token();
        User user = publisher("wildcard", "12.0", "跑腿", token, 0).user();
        TradePost percent = publish(user, token + " 50% 回馈");
        TradePost underscore = publish(user, token + " A_1 借用");
        publish(user, token + " 普通跑腿");

        Set<Long> byPercent = ids(postService.hallPage(PostType.BOUNTY, null,
                token + " 50%", null, null, "rank", null, 12));
        assertEquals(Set.of(percent.getId()), byPercent, "% 必须当字面量，不能变成通配符");

        Set<Long> byUnderscore = ids(postService.hallPage(PostType.BOUNTY, null,
                token + " A_1", null, null, "rank", null, 12));
        assertEquals(Set.of(underscore.getId()), byUnderscore, "_ 不是单字符通配");
    }

    @Test
    void invited_posts_are_absent_from_every_page_and_facet() {
        String token = token();
        Publisher publisher = publisher("invited", "12.0", "跑腿", token, 3);
        User invitee = register("invited_invitee");

        InviteReq request = new InviteReq();
        request.setInviteeId(invitee.getId());
        request.setTitle(token + " 定向邀请单");
        request.setDescription("只给一个人接");
        request.setPrice(new BigDecimal("5.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost invited = postService.publishInvite(publisher.user().getId(), request, UUID.randomUUID());

        List<Long> walked = walk(token, "rank", 2);
        assertFalse(walked.contains(invited.getId()), "定向帖任何一页都不该出现");
        assertEquals(publisher.postIds().size(), new HashSet<>(walked).size());

        List<HallFacetView> facets = postService.facets(PostType.BOUNTY, token, null, null);
        assertEquals(1, facets.size());
        assertEquals(3, facets.get(0).count(), "分类计数也不该把定向帖算进去");
    }

    @Test
    void facets_match_hall_visibility() {
        String token = token();
        publisher("f_excellent", "12.0", "跑腿", token, 4);
        publisher("f_good", "8.0", "设计制作", token, 3);
        publisher("f_severe", "1.0", "生活互助", token, 2);
        publisher("f_blocked", "-1.0", "其他", token, 5);

        List<HallFacetView> facets = postService.facets(PostType.BOUNTY, token, null, null);
        Map<String, Long> byCategory = new HashMap<>();
        facets.forEach(facet -> byCategory.put(facet.category(), facet.count()));

        assertEquals(4L, byCategory.get("跑腿"));
        assertEquals(3L, byCategory.get("设计制作"));
        assertEquals(2L, byCategory.get("生活互助"));
        assertNull(byCategory.get("其他"), "负履约分的分类不参与计数");
        assertEquals(9L, facets.stream().mapToLong(HallFacetView::count).sum(),
                "计数总和必须等于可见行数");
        assertEquals(9, walk(token, "rank", 4).size());
    }

    @Test
    void direct_page_jump_matches_cursor_walk() {
        String token = token();
        publisher("jump", "12.0", "跑腿", token, 10);

        // 基准：cursor 逐页翻出来的顺序
        List<Long> walked = walk(token, "rank", 3);

        // 直跳第 2、3、4 页：同样的排序、同样的切片
        List<Long> jumpedSecond = new ArrayList<>();
        postService.hallPage(PostType.BOUNTY, null, token, null, null, "rank", null, 3, 2)
                .items().forEach(post -> jumpedSecond.add(post.getId()));
        List<Long> jumpedThird = new ArrayList<>();
        HallPageView third = postService.hallPage(PostType.BOUNTY, null, token, null, null, "rank", null, 3, 3);
        third.items().forEach(post -> jumpedThird.add(post.getId()));
        List<Long> jumpedFourth = new ArrayList<>();
        HallPageView fourth = postService.hallPage(PostType.BOUNTY, null, token, null, null, "rank", null, 3, 4);
        fourth.items().forEach(post -> jumpedFourth.add(post.getId()));

        assertEquals(walked.subList(3, 6), jumpedSecond, "直跳第 2 页必须与 cursor 翻出的第 2 页一致");
        assertEquals(walked.subList(6, 9), jumpedThird, "直跳第 3 页必须与 cursor 翻出的第 3 页一致");
        assertTrue(third.hasMore(), "10 条按每页 3 条共 4 页，第 3 页之后还有下一页");
        assertEquals(walked.subList(9, 10), jumpedFourth, "直跳第 4 页必须与 cursor 翻出的第 4 页一致");
        assertFalse(fourth.hasMore(), "最后一页不该再有下一页");

        // 页码越界：空页兜底，而不是报错
        HallPageView beyond = postService.hallPage(PostType.BOUNTY, null, token, null, null, "rank", null, 3, 99);
        assertTrue(beyond.items().isEmpty());
        assertFalse(beyond.hasMore());
    }

    // ---------------------------------------------------------------- helpers

    private record Publisher(User user, List<Long> postIds) {
    }

    private Publisher publisher(String prefix, String fulfilPoints, String category,
                                String token, int posts) {
        User user = register(prefix);
        fulfilService.ensure(user.getId());
        walletService.recharge(user.getId(), new BigDecimal("1000.00"));
        entityManager.flush();
        jdbcTemplate.update("update t_user_credit set fulfil_points = ?, updated_at = ? where user_id = ?",
                new BigDecimal(fulfilPoints), LocalDateTime.now(), user.getId());
        entityManager.clear();

        List<Long> postIds = new ArrayList<>();
        for (int index = 0; index < posts; index++) {
            postIds.add(publish(user, token + " 悬赏 " + prefix + " " + index, category).getId());
        }
        return new Publisher(user, postIds);
    }

    private TradePost publish(User publisher, String title) {
        return publish(publisher, title, "跑腿");
    }

    private TradePost publish(User publisher, String title, String category) {
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("大厅分页测试");
        request.setPrice(new BigDecimal("5.00"));
        request.setCategory(category);
        request.setDeadline(LocalDateTime.now().plusDays(2));
        return postService.publish(publisher.getId(), request, UUID.randomUUID());
    }

    /** 翻到底，返回全部 id（按翻页顺序） */
    private List<Long> walk(String keyword, String sort, int size) {
        List<Long> ids = new ArrayList<>();
        String cursor = page(keyword, sort, size, null, ids);
        int guard = 0;
        while (cursor != null) {
            cursor = page(keyword, sort, size, cursor, ids);
            if (++guard > 50) {
                fail("翻页没有终止，可能是 nextCursor 一直有值");
            }
        }
        return ids;
    }

    /** 取一页并追加到 out，返回下一页游标 */
    private String page(String keyword, String sort, int size, String cursor, List<Long> out) {
        HallPageView page = postService.hallPage(PostType.BOUNTY, null, keyword, null, null, sort, cursor, size);
        page.items().forEach(post -> out.add(post.getId()));
        assertEquals(page.hasMore(), page.nextCursor() != null, "hasMore 与 nextCursor 必须一致");
        return page.nextCursor();
    }

    private Set<Long> ids(HallPageView page) {
        return page.items().stream().map(TradePost::getId).collect(java.util.stream.Collectors.toSet());
    }

    private String token() {
        return "s7hall" + System.nanoTime();
    }

    private User register(String prefix) {
        return userService.register(prefix + "_" + SEQUENCE.incrementAndGet(),
                "123456", "123456", "大厅分页测试");
    }
}
