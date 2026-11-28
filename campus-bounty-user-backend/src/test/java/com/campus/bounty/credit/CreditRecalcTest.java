package com.campus.bounty.credit;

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
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class CreditRecalcTest {
    @Autowired
    CreditRecalcService recalcService;
    @Autowired
    UserCreditRepository userCreditRepository;
    @Autowired
    CreditEventRepository creditEventRepository;
    @Autowired
    ReviewRepository reviewRepository;
    @Autowired
    ReviewService reviewService;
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
    void legacy_rows_without_score_are_excluded() {
        User buyer = register("recalc_legacy_buyer");
        User seller = register("recalc_legacy_seller");
        TradeOrder order = completedOrder(buyer, seller);
        legacyReview(order, buyer, seller);

        recalcService.recalcOne(seller.getId());

        UserCredit credit = userCreditRepository.findByUserId(seller.getId()).orElseThrow();
        // 没有星级就没有样本量，分数落回先验，而不是被当成 5 分
        assertEquals(0, credit.getReviewCount());
        assertEquals(0, credit.getCreditScore().compareTo(new BigDecimal("4.00")));
    }

    @Test
    void folded_reviews_do_not_count() {
        User buyer = register("recalc_fold_buyer");
        User seller = register("recalc_fold_seller");
        TradeOrder order = completedOrder(buyer, seller);
        Review review = reviewService.submit(order.getId(), buyer.getId(), req(1));

        // 折叠 = 展示但零权重。判定恶意差评之后分数要立刻回升
        recalcService.recalcOne(seller.getId());
        BigDecimal foldedOut = userCreditRepository.findByUserId(seller.getId()).orElseThrow().getCreditScore();
        assertEquals(0, foldedOut.compareTo(new BigDecimal("3.50")), "一条一星应把 4.00 拉到 3.50");

        jdbcTemplate.update("update t_review set status = 'FOLDED', weight = 0.00 where id = ?", review.getId());
        recalcService.recalcOne(seller.getId());

        UserCredit credit = userCreditRepository.findByUserId(seller.getId()).orElseThrow();
        assertEquals(0, credit.getCreditScore().compareTo(new BigDecimal("4.00")), "折叠后应回到先验");
        assertEquals(0, credit.getReviewCount());
    }

    @Test
    void submitting_a_review_updates_the_snapshot_immediately() {
        User buyer = register("recalc_same_tx_buyer");
        User seller = register("recalc_same_tx_seller");
        TradeOrder order = completedOrder(buyer, seller);

        reviewService.submit(order.getId(), buyer.getId(), req(5));

        // 评价与分数之间不存在中间态：方法返回后立刻可读到新分
        UserCredit credit = userCreditRepository.findByUserId(seller.getId()).orElseThrow();
        assertEquals(0, credit.getCreditScore().compareTo(new BigDecimal("4.17")));
        assertEquals(1, credit.getReviewCount());
    }

    @Test
    void recalc_never_clobbers_fulfil_points() {
        User buyer = register("recalc_fulfil_buyer");
        User seller = register("recalc_fulfil_seller");
        TradeOrder order = completedOrder(buyer, seller);
        jdbcTemplate.update("update t_user_credit set fulfil_points = 5.0 where user_id = ?", seller.getId());

        reviewService.submit(order.getId(), buyer.getId(), req(5));

        // 重算只写口碑分相关列。若改成实体 save()，这里会被读表那一刻的 12.0 覆盖，
        // 一次真实的扣分就无声消失了
        UserCredit credit = userCreditRepository.findByUserId(seller.getId()).orElseThrow();
        assertEquals(0, credit.getFulfilPoints().compareTo(new BigDecimal("5.0")));
        assertEquals(0, credit.getCreditScore().compareTo(new BigDecimal("4.17")));
    }

    @Test
    void recalc_writes_only_when_the_value_changed() {
        User buyer = register("recalc_idle_buyer");
        User seller = register("recalc_idle_seller");
        TradeOrder order = completedOrder(buyer, seller);
        reviewService.submit(order.getId(), buyer.getId(), req(5));

        int changedAgain = recalcService.recalcPage(List.of(seller.getId()));

        // 夜间任务常态应几乎不写库，否则每轮都是全表更新
        assertEquals(0, changedAgain);
    }

    @Test
    void ontime_rate_stays_null_until_there_is_something_to_measure() {
        User buyer = register("recalc_ontime_buyer");
        User seller = register("recalc_ontime_seller");
        TradeOrder order = completedOrder(buyer, seller);
        jdbcTemplate.update("update trade_order set due_at = null where id = ?", order.getId());

        recalcService.recalcOne(seller.getId());

        UserCredit credit = userCreditRepository.findByUserId(seller.getId()).orElseThrow();
        // 没有 due_at 就是没测量。显示成 100% 准时是伪造数据
        assertNull(credit.getOntimeRate());
        assertEquals(1, credit.getOrdersCompleted());
    }

    @Test
    void ontime_rate_is_measured_when_due_at_exists() {
        User buyer = register("recalc_measured_buyer");
        User seller = register("recalc_measured_seller");
        TradeOrder order = completedOrder(buyer, seller);
        jdbcTemplate.update("update trade_order set due_at = ?, confirmed_at = ? where id = ?",
                LocalDateTime.now().minusDays(1), LocalDateTime.now().minusDays(2), order.getId());

        recalcService.recalcOne(seller.getId());

        UserCredit credit = userCreditRepository.findByUserId(seller.getId()).orElseThrow();
        assertEquals(0, credit.getOntimeRate().compareTo(new BigDecimal("100.00")));
    }

    @Test
    void nightly_sweep_is_not_wrapped_in_one_transaction() throws NoSuchMethodException {
        Method sweep = CreditRecalcScheduler.class.getDeclaredMethod("nightlyRecalc");

        // 共享库只有 2 个连接：整轮扫描包在一个事务里会独占其一，前台请求直接超时
        assertFalse(sweep.isAnnotationPresent(Transactional.class),
                "调度方法不得持有长事务，必须分页交给短事务");
        assertTrue(sweep.isAnnotationPresent(Scheduled.class));
    }

    @Test
    void user_without_any_review_sits_at_the_prior() {
        User lonely = register("recalc_lonely");

        recalcService.recalcOne(lonely.getId());

        // 注册时快照已是 4.00，重算不该再写一行
        UserCredit credit = userCreditRepository.findByUserId(lonely.getId()).orElseThrow();
        assertEquals(0, credit.getCreditScore().compareTo(new BigDecimal("4.00")));
        assertEquals(0, credit.getReviewCount());
    }

    @Test
    void missing_snapshot_row_is_created_before_the_bulk_update() {
        User orphan = register("recalc_orphan");
        // 只跑过 schema.sql 的演示库、或迁移补行漏掉的场景
        jdbcTemplate.update("delete from t_user_credit where user_id = ?", orphan.getId());

        int changed = recalcService.recalcPage(List.of(orphan.getId()));

        // 补行必须先 flush 才能被 JPQL 批量 UPDATE 看到，否则这里会是 0 且用户永远没分
        assertEquals(1, changed);
        UserCredit credit = userCreditRepository.findByUserId(orphan.getId()).orElseThrow();
        assertEquals(0, credit.getCreditScore().compareTo(new BigDecimal("4.00")));
        assertEquals(0, credit.getFulfilPoints().compareTo(new BigDecimal("12.0")));
    }

    private ReviewSubmitReq req(int score) {
        ReviewSubmitReq request = new ReviewSubmitReq();
        request.setScore(score);
        request.setContent("重算用例");
        return request;
    }

    /** 直接建一条没有星级的评价，模拟 S6 之前的历史行 */
    private void legacyReview(TradeOrder order, User buyer, User seller) {
        Review review = new Review();
        review.setOrderId(order.getId());
        review.setFromUserId(buyer.getId());
        review.setToUserId(seller.getId());
        review.setContent("老数据没有星级");
        review.setStatus(ReviewStatus.VISIBLE);
        review.setWeight(new BigDecimal("1.00"));
        reviewRepository.save(review);
    }

    private TradeOrder completedOrder(User buyer, User seller) {
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        PublishReq request = new PublishReq();
        request.setTitle("口碑分测试");
        request.setDescription("用于 S6 重算引擎的用例");
        request.setPrice(new BigDecimal("10.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder order = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED).orElseThrow();
        orderService.accept(order.getId(), seller.getId());
        orderService.deliver(order.getId(), seller.getId(), DeliveryFixtures.online());
        orderService.confirm(order.getId(), buyer.getId());
        return orderRepository.findById(order.getId()).orElseThrow();
    }

    private User register(String username) {
        return userService.register(username, "123456", "123456", "重算用户");
    }
}
