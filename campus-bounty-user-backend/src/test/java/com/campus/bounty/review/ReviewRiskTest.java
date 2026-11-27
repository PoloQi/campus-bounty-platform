package com.campus.bounty.review;

import com.campus.bounty.credit.UserCredit;
import com.campus.bounty.credit.UserCreditRepository;
import com.campus.bounty.review.dto.AdminReviewRow;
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
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class ReviewRiskTest {
    @Autowired
    ReviewService reviewService;
    @Autowired
    ReviewRepository reviewRepository;
    @Autowired
    UserCreditRepository userCreditRepository;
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

    private static final java.util.concurrent.atomic.AtomicLong sequence =
            new java.util.concurrent.atomic.AtomicLong();

    @Test
    void star_only_review_gets_half_weight() {
        User seller = freshSeller("a");
        // completedOrderFrom 内部已让买家先交付过一笔，隔离开 NEW_REVIEWER，只测纯打星
        User buyer = register("ex");
        TradeOrder order = completedOrderFrom(buyer, seller);
        Review saved = reviewService.submit(order.getId(), buyer.getId(), req(5, "好"));

        assertEquals(0, saved.getWeight().compareTo(new BigDecimal("0.50")));
        assertEquals(ReviewStatus.VISIBLE, saved.getStatus());
        assertTrue(saved.getFlags().contains(ReviewFlags.STAR_ONLY));
    }

    @Test
    void reviewer_who_never_delivered_is_flagged_but_not_penalised() {
        User seller = freshSeller("b");
        // 一个从没完成过任何订单的买家来评价：可信度打折，但不拦
        // 从没完成过任何订单的买家来评价：可信度打折，但不拦
        User rookie = register("rn");
        walletService.recharge(rookie.getId(), new BigDecimal("500.00"));
        TradePost post = publish(rookie, "新人测试帖");
        TradeOrder rookieOrder = orderRepository.findByPostId(post.getId()).orElseThrow();
        orderService.accept(rookieOrder.getId(), seller.getId());
        orderService.deliver(rookieOrder.getId(), seller.getId(), DeliveryFixtures.online());
        orderService.confirm(rookieOrder.getId(), rookie.getId());

        Review saved = reviewService.submit(rookieOrder.getId(), rookie.getId(), req(4, "内容够长了没问题"));
        // 买家刚完成一笔订单，若按「完成过订单」判，这个信号永远为假

        assertTrue(saved.getFlags().contains(ReviewFlags.NEW_REVIEWER), saved.getFlags());
        // 不降权：否则 S6-2 的「一条五星 → 4.17」会变成 4.09，等于用弱信号改掉计分口径
        assertEquals(0, saved.getWeight().compareTo(BigDecimal.ONE));
    }

    @Test
    void third_review_within_ten_minutes_goes_pending() {
        User seller = freshSeller("c");

        Review first = reviewByDifferentBuyer(seller, 1);
        Review second = reviewByDifferentBuyer(seller, 2);
        Review third = reviewByDifferentBuyer(seller, 3);

        assertEquals(ReviewStatus.VISIBLE, first.getStatus());
        assertEquals(ReviewStatus.VISIBLE, second.getStatus());
        // 第三起进待审：不展示也不计分，等人工处置
        assertEquals(ReviewStatus.PENDING, third.getStatus());
        assertEquals(0, third.getWeight().compareTo(BigDecimal.ZERO));
        assertTrue(third.getFlags().contains(ReviewFlags.BURST));
    }

    @Test
    void pending_review_is_excluded_from_the_repute_score() {
        User seller = freshSeller("d");
        reviewByDifferentBuyer(seller, 1);
        reviewByDifferentBuyer(seller, 2);
        Review burst = reviewByDifferentBuyer(seller, 3);

        UserCredit credit = userCreditRepository.findByUserId(seller.getId()).orElseThrow();

        // 待审的那条不计入样本量，否则「先计分再人工撤销」会让分数来回跳
        assertEquals(2, credit.getReviewCount());
        assertEquals(ReviewStatus.PENDING, reviewRepository.findById(burst.getId()).orElseThrow().getStatus());
    }

    @Test
    void flags_are_not_exposed_to_regular_users() {
        User seller = freshSeller("e");
        reviewByDifferentBuyer(seller, 9);

        List<com.campus.bounty.review.dto.ReviewView> wall = reviewService.ofUser(seller.getId());
        assertFalse(wall.isEmpty());
        // 用户端视图连字段都没有，靠前端「记得不显示」是防不住的
        assertTrue(java.util.Arrays.stream(com.campus.bounty.review.dto.ReviewView.class.getDeclaredFields())
                .noneMatch(field -> field.getName().equals("flags")));
        assertTrue(java.util.Arrays.stream(AdminReviewRow.class.getDeclaredFields())
                .anyMatch(field -> field.getName().equals("flags")), "管理端必须看得到判定依据");
    }

    private ReviewSubmitReq req(int score, String content) {
        ReviewSubmitReq request = new ReviewSubmitReq();
        request.setScore(score);
        request.setContent(content);
        return request;
    }

    private User freshSeller(String tag) {
        return register("rs" + tag);
    }

    /** 每个买家都是一笔独立完成单的卖家，避开 NEW_REVIEWER，只测突增 */
    /**
     * 突增的信号形态是「量大且没写内容」，所以这里故意用极短正文。
     * 写得清楚的好评即使密集也不该进待审队列。
     */
    private Review reviewByDifferentBuyer(User seller, int marker) {
        User buyer = register("rb" + marker);
        TradeOrder order = completedOrderFrom(buyer, seller);
        return reviewService.submit(order.getId(), buyer.getId(), req(5, SHORT_CONTENTS[marker % SHORT_CONTENTS.length]));
    }

    private static final String[] SHORT_CONTENTS = {"好", "不错", "可以"};

    private TradeOrder completedOrderFrom(User buyer, User seller) {
        walletService.recharge(buyer.getId(), new BigDecimal("500.00"));
        // 让买家自己也攒一笔完成单，否则 NEW_REVIEWER 会先触发，测不到本用例想测的信号
        giveOneCompletedOrder(buyer, seller);
        TradePost post = publish(buyer, "异常评价测试帖");
        TradeOrder order = orderRepository.findByPostId(post.getId()).orElseThrow();
        orderService.accept(order.getId(), seller.getId());
        orderService.deliver(order.getId(), seller.getId(), DeliveryFixtures.online());
        orderService.confirm(order.getId(), buyer.getId());
        return orderRepository.findById(order.getId()).orElseThrow();
    }

    private void giveOneCompletedOrder(User buyer, User helper) {
        walletService.recharge(helper.getId(), new BigDecimal("500.00"));
        TradePost post = publish(helper, "买家垫单帖");
        TradeOrder order = orderRepository.findByPostId(post.getId()).orElseThrow();
        orderService.accept(order.getId(), buyer.getId());
        orderService.deliver(order.getId(), buyer.getId(), DeliveryFixtures.online());
        orderService.confirm(order.getId(), helper.getId());
    }

    private TradePost publish(User publisher, String title) {
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("S6 异常评价识别用例");
        request.setPrice(new BigDecimal("10.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        return postService.publish(publisher.getId(), request, UUID.randomUUID());
    }

    /**
     * username 列是 VARCHAR(40)，靠拼前缀 + nanoTime 很容易越界（本用例实测 69 字符）。
     * 统一用「短前缀 + 递增序号」，唯一性由计数器保证，与名字长度无关。
     */
    private User register(String prefix) {
        return userService.register(prefix + sequence.incrementAndGet(), "123456", "123456", "风控用户");
    }
}
