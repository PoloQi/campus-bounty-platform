package com.campus.bounty.credit;

import com.campus.bounty.credit.dto.TakerRowView;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
class TakerBoardTest {
    private static final AtomicLong SEQUENCE = new AtomicLong();

    @Autowired
    TakerBoardService boardService;
    @Autowired
    UserService userService;
    @Autowired
    FulfilService fulfilService;
    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void gate_requires_min_reviews_and_completed_orders() {
        // 恰好 2 单 + 2 条有效评价是入榜边界；minSample 仍为 4，
        // 因此该用户信用页会显示「暂无评分」——解耦是预期行为。
        long qualified = taker("ok", "4.80", 2, 2, "12.0");
        long lowReviews = taker("lowrev", "5.00", 1, 999, "12.0");
        long lowOrders = taker("loword", "5.00", 999, 1, "12.0");

        List<Long> ids = ids(mine(qualified, lowReviews, lowOrders));

        assertTrue(ids.contains(qualified), "恰好 2 条有效评价 + 2 单应入榜");
        assertFalse(ids.contains(lowReviews), "仅 1 条有效评价不应入榜");
        assertFalse(ids.contains(lowOrders), "仅 1 单不应入榜");
    }

    @Test
    void board_sorts_by_credit_score_then_completed_orders() {
        long lessVolume = taker("a", "5.00", 999, 999, "12.0");
        long moreVolume = taker("b", "5.00", 999, 1000, "12.0");
        long lowerScore = taker("c", "4.90", 999, 2000, "12.0");

        List<TakerRowView> mine = mine(lessVolume, moreVolume, lowerScore);
        List<Long> ids = ids(mine);

        assertTrue(ids.indexOf(moreVolume) < ids.indexOf(lessVolume), "同分时应先看完成单量");
        assertTrue(ids.indexOf(lessVolume) < ids.indexOf(lowerScore), "口碑分优先于单量");
        assertTrue(mine.get(0).rank() < mine.get(1).rank(), "rank 随榜单顺序严格递增");
        assertTrue(mine.get(1).rank() < mine.get(2).rank(), "rank 随榜单顺序严格递增");
    }

    @Test
    void negative_fulfil_points_are_excluded() {
        long blocked = taker("blocked", "5.00", 999, 999, "-0.5");

        assertFalse(ids(mine(blocked)).contains(blocked), "负履约分不入榜");
    }

    @Test
    void categories_are_aggregated_and_limited_to_two() {
        long seller = taker("cat", "5.00", 999, 999, "12.0");
        long buyer = buyer("catbuyer");
        completeOrder(buyer, seller, "跑腿");
        completeOrder(buyer, seller, "跑腿");
        completeOrder(buyer, seller, "代取");
        completeOrder(buyer, seller, "打印");

        TakerRowView row = mine(seller).stream()
                .filter(item -> item.userId().equals(seller))
                .findFirst()
                .orElseThrow();

        assertEquals(List.of("跑腿", "代取"), row.categories(),
                "按单量降序取前二；并列按分类名升序");
    }

    @Test
    void single_category_still_returns_one_item() {
        long seller = taker("onecat", "5.00", 999, 999, "12.0");
        long buyer = buyer("onecatbuyer");
        completeOrder(buyer, seller, "跑腿");
        completeOrder(buyer, seller, "跑腿");

        TakerRowView row = mine(seller).stream()
                .filter(item -> item.userId().equals(seller))
                .findFirst()
                .orElseThrow();

        assertEquals(List.of("跑腿"), row.categories());
    }

    @Test
    void missing_nickname_falls_back_to_neutral_label_not_username() {
        User user = userService.register("tb_noname_" + SEQUENCE.incrementAndGet(),
                "123456", "123456", "临时昵称");
        jdbcTemplate.update("update t_user set nickname = null where id = ?", user.getId());
        fulfilService.ensure(user.getId());
        jdbcTemplate.update("""
                update t_user_credit
                set credit_score = ?, review_count = ?, orders_completed = ?, fulfil_points = ?
                where user_id = ?
                """, new BigDecimal("5.00"), 999, 999, new BigDecimal("12.0"), user.getId());

        TakerRowView row = mine(user.getId()).stream()
                .filter(item -> item.userId().equals(user.getId()))
                .findFirst()
                .orElseThrow();

        assertEquals("同学 #" + user.getId(), row.nickname());
        assertFalse(row.nickname().contains(user.getUsername()), "昵称缺失时不得回退 username");
    }

    @Test
    void taker_rows_carry_no_private_identity_fields() {
        Set<String> forbidden = Set.of("username", "contact", "address", "college", "major",
                "grade", "studentNo", "email", "phone");
        for (RecordComponent component : TakerRowView.class.getRecordComponents()) {
            assertFalse(forbidden.contains(component.getName()),
                    "达人榜 DTO 不应暴露身份字段：" + component.getName());
        }
    }

    @Test
    void inactive_users_are_excluded() {
        long user = taker("inactive", "5.00", 999, 999, "12.0");
        jdbcTemplate.update("update t_user set status = 'BANNED' where id = ?", user);

        assertFalse(ids(mine(user)).contains(user), "停用账号不入榜");
    }

    private List<TakerRowView> mine(long... userIds) {
        Set<Long> wanted = java.util.Arrays.stream(userIds).boxed()
                .collect(java.util.stream.Collectors.toSet());
        return boardService.board().stream()
                .filter(row -> wanted.contains(row.userId()))
                .toList();
    }

    private List<Long> ids(List<TakerRowView> rows) {
        return rows.stream().map(TakerRowView::userId).toList();
    }

    private long taker(String prefix, String score, int reviews, int orders, String fulfil) {
        User user = userService.register("tb_" + prefix + "_" + SEQUENCE.incrementAndGet(),
                "123456", "123456", "达人" + prefix);
        fulfilService.ensure(user.getId());
        jdbcTemplate.update("""
                update t_user_credit
                set credit_score = ?, review_count = ?, orders_completed = ?, fulfil_points = ?
                where user_id = ?
                """, new BigDecimal(score), reviews, orders, new BigDecimal(fulfil), user.getId());
        return user.getId();
    }

    private long buyer(String prefix) {
        return userService.register("tb_buy_" + prefix + "_" + SEQUENCE.incrementAndGet(),
                "123456", "123456", "买家").getId();
    }

    /** 只造「已完成订单 + 帖子分类」，榜单只读信用快照与分类聚合，不需要真实流转 */
    private void completeOrder(long buyerId, long sellerId, String category) {
        jdbcTemplate.update("""
                insert into trade_post
                  (publisher_id, type, title, description, price, category, status, created_at)
                values (?, 'BOUNTY', ?, ?, ?, ?, 'OPEN', now())
                """, buyerId, "达人榜分类用例", "达人榜分类用例", new BigDecimal("10.00"), category);
        Long postId = jdbcTemplate.queryForObject("select max(id) from trade_post", Long.class);
        assertNotNull(postId);
        jdbcTemplate.update("""
                insert into trade_order
                  (post_id, buyer_id, seller_id, amount, status,
                   cancel_penalty, refunded_amount, created_at, updated_at)
                values (?, ?, ?, ?, 'COMPLETED', 0.00, 0.00, now(), now())
                """, postId, buyerId, sellerId, new BigDecimal("10.00"));
    }
}