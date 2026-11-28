package com.campus.bounty.credit;

import com.campus.bounty.credit.dto.UserCreditView;
import com.campus.bounty.review.Review;
import com.campus.bounty.review.ReviewRepository;
import com.campus.bounty.review.ReviewService;
import com.campus.bounty.review.ReviewStatus;
import com.campus.bounty.review.dto.ReviewSubmitReq;
import com.campus.bounty.support.DeliveryFixtures;
import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.trade.TradeOrderService;
import com.campus.bounty.trade.TradePost;
import com.campus.bounty.trade.TradePostService;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class CreditViewTest {
    private static final AtomicLong SEQUENCE = new AtomicLong();

    @Autowired
    CreditViewService creditViewService;
    @Autowired
    FulfilService fulfilService;
    @Autowired
    ReviewService reviewService;
    @Autowired
    ReviewRepository reviewRepository;
    @Autowired
    UserService userService;
    @Autowired
    WalletService walletService;
    @Autowired
    TradePostService postService;
    @Autowired
    TradeOrderService orderService;
    @Autowired
    TradeOrderRepository orderRepository;
    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void credit_view_hides_the_number_until_four_reviews() {
        User seller = register("cv_a");
        reviewFrom(seller, false);
        reviewFrom(seller, false);
        reviewFrom(seller, false);

        UserCreditView view = creditViewService.view(seller.getId(), seller.getId());

        // S6-1：不足最小样本量时不给数字，页面显示「已完成 N 单」
        assertFalse(view.isShowScore());
        assertNull(view.getCreditScore(), "不展示就要真的不下发，不能靠前端藏");
        assertEquals(3, view.getReviewCount());
    }

    @Test
    void credit_view_shows_the_number_at_four_reviews() {
        User seller = register("cv_b");
        for (int index = 0; index < 4; index++) {
            reviewFrom(seller, false);
        }

        UserCreditView view = creditViewService.view(seller.getId(), seller.getId());

        assertTrue(view.isShowScore());
        assertNotNull(view.getCreditScore());
        assertEquals(4, view.getReviewCount());
    }

    @Test
    void credit_view_never_exposes_personal_information() {
        User seller = register("cv_c");

        UserCreditView view = creditViewService.view(seller.getId(), seller.getId());

        Set<String> fields = Arrays.stream(UserCreditView.class.getDeclaredFields())
                .map(Field::getName).collect(Collectors.toSet());
        for (String forbidden : List.of("college", "major", "grade", "contact", "verifyStatus", "passwordHash")) {
            assertFalse(fields.contains(forbidden), "信用主页不得暴露个人信息字段 " + forbidden);
        }
    }

    @Test
    void event_feed_is_visible_only_to_the_owner() {
        User seller = register("cv_d");
        // 履约分初值就是上限 12，正向事件的有效增量为 0、按设计不写流水，
        // 所以这里必须造一次真实扣分，否则这个用例其实在断言空集合
        fulfilService.apply(seller.getId(), CreditEvent.EVENT_LIABLE, new BigDecimal("-3"),
                "PENALTY", 7_000_001L, "信用页用例扣分");

        UserCreditView self = creditViewService.view(seller.getId(), seller.getId());
        UserCreditView other = creditViewService.view(seller.getId(), register("cv_e").getId());

        assertNotNull(self.getRecentEvents());
        assertFalse(self.getRecentEvents().isEmpty(), "本人应看到自己的事件流水");
        assertNull(other.getRecentEvents(), "「某人某日被扣几分」属于隐私，不对外");
    }

    @Test
    void sub_scores_are_absent_from_the_public_wall() {
        User seller = register("cv_f");
        reviewFrom(seller, false);

        List<com.campus.bounty.review.dto.ReviewView> wall = reviewService.ofUser(seller.getId());

        assertFalse(wall.isEmpty());
        // 已拍板口径：采集子分，对外只展示综合分
        assertTrue(Arrays.stream(com.campus.bounty.review.dto.ReviewView.class.getDeclaredFields())
                .noneMatch(field -> field.getName().startsWith("scoreQuality")));
        assertNotNull(wall.get(0).getScore());
    }

    @Test
    void wall_puts_image_reviews_first() {
        User seller = register("cv_g");
        Review plain = reviewFrom(seller, false);
        Review rich = reviewFrom(seller, true);

        List<Long> order = reviewService.ofUser(seller.getId()).stream()
                .map(com.campus.bounty.review.dto.ReviewView::getId).toList();

        // 后发的普通评价 id 更大，但带图带长文的那条要排在前
        assertTrue(rich.getId() > plain.getId());
        assertEquals(List.of(rich.getId(), plain.getId()), order);
    }

    @Test
    void hidden_reviews_are_absent_from_the_wall() {
        User seller = register("cv_h");
        Review review = reviewFrom(seller, false);
        jdbcTemplate.update("update t_review set status = 'HIDDEN', weight = 0.00 where id = ?", review.getId());

        List<com.campus.bounty.review.dto.ReviewView> wall = reviewService.ofUser(seller.getId());

        assertTrue(wall.isEmpty(), "被判虚假的评价不该再流通：" + wall.size());
    }

    @Test
    void folded_reviews_sink_to_the_bottom_but_stay_visible() {
        User seller = register("cv_i");
        Review first = reviewFrom(seller, false);
        Review second = reviewFrom(seller, false);
        jdbcTemplate.update("update t_review set status = 'FOLDED', weight = 0.00 where id = ?",
                second.getId());

        List<Long> order = reviewService.ofUser(seller.getId()).stream()
                .map(com.campus.bounty.review.dto.ReviewView::getId).toList();

        // 折叠 = 还看得见，但排在最后
        assertEquals(List.of(first.getId(), second.getId()), order);
        assertEquals(ReviewStatus.FOLDED.name(),
                reviewService.ofUser(seller.getId()).get(1).getStatus());
    }

    /** @param withMedia 带图 + 足够长的正文，用来验证评价墙排序 */
    private Review reviewFrom(User seller, boolean withMedia) {
        User buyer = register("cb");
        TradeOrder order = completedOrder(buyer, seller);
        ReviewSubmitReq request = new ReviewSubmitReq();
        request.setScore(5);
        request.setContent(withMedia ? "这是一条足够长的评价，写清楚了对方交付的具体内容" : "不错");
        if (withMedia) {
            request.setImages(List.of("/uploads/demo-review-a.jpg"));
        }
        Review saved = reviewService.submit(order.getId(), buyer.getId(), request);
        // 把已有评价挪出 10 分钟突增窗口，否则第 3 条起会被判 BURST 转待审、不计分，
        // 本用例就变成在测突增而不是最小样本量
        jdbcTemplate.update("update t_review set created_at = ? where to_user_id = ?",
                LocalDateTime.now().minusMinutes(11), seller.getId());
        return saved;
    }

    private TradeOrder completedOrder(User buyer, User seller) {
        walletService.recharge(buyer.getId(), new BigDecimal("500.00"));
        TradePost post = publish(buyer);
        TradeOrder order = orderRepository.findByPostId(post.getId()).orElseThrow();
        orderService.accept(order.getId(), seller.getId());
        orderService.deliver(order.getId(), seller.getId(), DeliveryFixtures.online());
        orderService.confirm(order.getId(), buyer.getId());
        return orderRepository.findById(order.getId()).orElseThrow();
    }

    private TradePost publish(User buyer) {
        PublishReq request = new PublishReq();
        request.setTitle("信用主页用例");
        request.setDescription("S6 评价墙与信用页用例");
        request.setPrice(new BigDecimal("10.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        return postService.publish(buyer.getId(), request, UUID.randomUUID());
    }

    /** username 列只有 40 字符，唯一性交给计数器而不是拼时间戳 */
    private User register(String prefix) {
        return userService.register(prefix + SEQUENCE.incrementAndGet(), "123456", "123456", "信用页用户");
    }
}
