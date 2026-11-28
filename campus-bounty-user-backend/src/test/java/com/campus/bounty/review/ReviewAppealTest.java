package com.campus.bounty.review;

import com.campus.bounty.common.BizException;
import com.campus.bounty.credit.UserCredit;
import com.campus.bounty.credit.UserCreditRepository;
import com.campus.bounty.review.dto.ReviewAppealReq;
import com.campus.bounty.review.dto.ReviewHandleReq;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class ReviewAppealTest {
    @Autowired
    ReviewService reviewService;
    @Autowired
    ReviewAppealService appealService;
    @Autowired
    ReviewRepository reviewRepository;
    @Autowired
    ReviewAppealRepository appealRepository;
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
    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void appeal_within_thirty_days_is_accepted() {
        Fixture fixture = new Fixture();
        Review review = fixture.review(1);

        ReviewAppeal appeal = appealService.apply(review.getId(), fixture.seller.getId(),
                req("MALICIOUS", "对方恶意差评，交付完全按约定"));

        assertEquals(ReviewAppeal.STATUS_PENDING, appeal.getStatus());
        assertEquals(review.getId(), appeal.getReviewId());
    }

    @Test
    void appeal_after_thirty_one_days_is_rejected() {
        Fixture fixture = new Fixture();
        Review review = fixture.review(1);
        jdbcTemplate.update("update t_review set created_at = ? where id = ?",
                LocalDateTime.now().minusDays(31), review.getId());

        assertThrows(BizException.class, () -> appealService.apply(review.getId(), fixture.seller.getId(),
                req("FALSE", "超期还想申诉")));
    }

    @Test
    void second_appeal_by_the_same_user_is_rejected() {
        Fixture fixture = new Fixture();
        Review review = fixture.review(1);
        appealService.apply(review.getId(), fixture.seller.getId(), req("MALICIOUS", "第一次申诉"));

        BizException rejected = assertThrows(BizException.class,
                () -> appealService.apply(review.getId(), fixture.seller.getId(), req("FALSE", "第二次申诉")));
        assertTrue(rejected.getMessage().contains("一次"), rejected.getMessage());
    }

    @Test
    void only_the_reviewed_party_can_appeal() {
        Fixture fixture = new Fixture();
        Review review = fixture.review(1);

        // 评价作者申诉自己写的评价，是在要求删除对方的表达，不属于本流程
        assertThrows(BizException.class, () -> appealService.apply(review.getId(), fixture.buyer.getId(),
                req("IRRELEVANT", "作者自己申诉")));
        assertThrows(BizException.class, () -> appealService.apply(review.getId(), fixture.outsider.getId(),
                req("IRRELEVANT", "路人申诉")));
    }

    @Test
    void unknown_appeal_type_is_rejected() {
        Fixture fixture = new Fixture();
        Review review = fixture.review(1);

        assertThrows(BizException.class, () -> appealService.apply(review.getId(), fixture.seller.getId(),
                req("WHATEVER", "不存在的类型")));
    }

    @Test
    void folding_a_review_lifts_the_repute_score() {
        Fixture fixture = new Fixture();
        Review review = fixture.review(1);
        appealService.apply(review.getId(), fixture.seller.getId(), req("MALICIOUS", "恶意差评"));
        BigDecimal before = credit(fixture.seller.getId()).getCreditScore();
        assertEquals(0, before.compareTo(new BigDecimal("3.50")), "一条一星应到 3.50");

        ReviewAppeal appeal = appealRepository.findByReviewIdOrderByIdDesc(review.getId()).get(0);
        appealService.handle(appeal.getId(), handle("FOLD_OR_HIDE", "确认为恶意差评"), fixture.adminId());

        Review handled = reviewRepository.findById(review.getId()).orElseThrow();
        assertEquals(ReviewStatus.FOLDED, handled.getStatus());
        assertEquals(0, handled.getWeight().compareTo(BigDecimal.ZERO));
        // 处置与重算同事务，提交后立刻可见回升，不需要等夜间任务
        assertEquals(0, credit(fixture.seller.getId()).getCreditScore().compareTo(new BigDecimal("4.00")));
    }

    @Test
    void upheld_appeal_hides_the_review_from_the_wall() {
        Fixture fixture = new Fixture();
        Review review = fixture.review(1);
        appealService.apply(review.getId(), fixture.seller.getId(), req("FALSE", "根本没做过这单"));
        ReviewAppeal appeal = appealRepository.findByReviewIdOrderByIdDesc(review.getId()).get(0);

        appealService.handle(appeal.getId(), handle("UPHELD", "评价内容虚假"), fixture.adminId());

        assertEquals(ReviewStatus.HIDDEN, reviewRepository.findById(review.getId()).orElseThrow().getStatus());
        assertTrue(reviewService.ofUser(fixture.seller.getId()).isEmpty(),
                "被判定虚假的评价不该再流通给任何人");
    }

    @Test
    void rejected_appeal_leaves_the_review_and_the_score_untouched() {
        Fixture fixture = new Fixture();
        Review review = fixture.review(1);
        appealService.apply(review.getId(), fixture.seller.getId(), req("ABUSIVE", "对方说话难听"));
        ReviewAppeal appeal = appealRepository.findByReviewIdOrderByIdDesc(review.getId()).get(0);
        BigDecimal scoreBefore = credit(fixture.seller.getId()).getCreditScore();

        appealService.handle(appeal.getId(), handle("REJECTED", "证据不足以认定恶意"), fixture.adminId());

        Review after = reviewRepository.findById(review.getId()).orElseThrow();
        assertEquals(ReviewStatus.VISIBLE, after.getStatus());
        assertEquals(0, credit(fixture.seller.getId()).getCreditScore().compareTo(scoreBefore),
                "驳回不该反过来改动评价");
    }

    @Test
    void appeal_status_cannot_be_handled_twice() {
        Fixture fixture = new Fixture();
        Review review = fixture.review(1);
        appealService.apply(review.getId(), fixture.seller.getId(), req("MALICIOUS", "恶意"));
        ReviewAppeal appeal = appealRepository.findByReviewIdOrderByIdDesc(review.getId()).get(0);
        appealService.handle(appeal.getId(), handle("FOLD_OR_HIDE", "折叠"), fixture.adminId());

        assertThrows(BizException.class,
                () -> appealService.handle(appeal.getId(), handle("UPHELD", "再处理一次"), fixture.adminId()));
    }

    @Test
    void handling_writes_an_audit_log() {
        Fixture fixture = new Fixture();
        Review review = fixture.review(1);
        appealService.apply(review.getId(), fixture.seller.getId(), req("MALICIOUS", "恶意差评"));
        ReviewAppeal appeal = appealRepository.findByReviewIdOrderByIdDesc(review.getId()).get(0);

        appealService.handle(appeal.getId(), handle("FOLD_OR_HIDE", "确认恶意"), fixture.adminId());

        Integer audits = jdbcTemplate.queryForObject(
                "select count(*) from t_admin_log where action = 'HANDLE_REVIEW_APPEAL' and target_id = ?",
                Integer.class, review.getId());
        assertEquals(1, audits);
        List<String> notified = jdbcTemplate.queryForList(
                "select type from t_notification where user_id = ? and type = 'REVIEW_APPEAL_HANDLED'",
                String.class, fixture.seller.getId());
        assertFalse(notified.isEmpty(), "申诉人必须收到结论");
    }

    @Test
    void buyer_can_appeal_a_review_received_from_seller() {
        // 双向都有申诉权：买家收到的卖家差评同样可申诉，唯一键按 (评价, 申诉人) 不冲突
        Fixture fixture = new Fixture();
        Review sellerReview = fixture.sellerReview(2);

        ReviewAppeal appeal = appealService.apply(sellerReview.getId(), fixture.buyer.getId(),
                req("IRRELEVANT", "内容与本单无关"));

        assertEquals(fixture.buyer.getId(), appeal.getApplicantId());
    }

    @Test
    void missing_comment_does_not_block_disposal() {
        Fixture fixture = new Fixture();
        Review review = fixture.review(1);
        appealService.apply(review.getId(), fixture.seller.getId(), req("FALSE", "虚假"));
        ReviewAppeal appeal = appealRepository.findByReviewIdOrderByIdDesc(review.getId()).get(0);

        ReviewHandleReq request = new ReviewHandleReq();
        request.setResult("UPHELD");

        assertEquals(ReviewAppeal.RESULT_UPHELD, appealService.handle(appeal.getId(), request, fixture.adminId())
                .getResult());
    }

    @Test
    void unknown_disposal_result_is_rejected() {
        Fixture fixture = new Fixture();
        Review review = fixture.review(1);
        appealService.apply(review.getId(), fixture.seller.getId(), req("FALSE", "虚假"));
        ReviewAppeal appeal = appealRepository.findByReviewIdOrderByIdDesc(review.getId()).get(0);

        assertThrows(BizException.class,
                () -> appealService.handle(appeal.getId(), handle("DELETE_EVERYTHING", "越权处置"), fixture.adminId()));
    }

    private ReviewAppealReq req(String type, String reason) {
        ReviewAppealReq request = new ReviewAppealReq();
        request.setType(type);
        request.setReason(reason);
        return request;
    }

    private ReviewHandleReq handle(String result, String comment) {
        ReviewHandleReq request = new ReviewHandleReq();
        request.setResult(result);
        request.setComment(comment);
        return request;
    }

    private UserCredit credit(Long userId) {
        return userCreditRepository.findByUserId(userId).orElseThrow();
    }

    /** 一单一买家差评，卖家是被评价方；同时备一个路人与一个管理员 */
    private class Fixture {
        final User buyer = register("appeal_buyer");
        final User seller = register("appeal_seller");
        final User outsider = register("appeal_outsider");
        final TradeOrder order = completedOrder(buyer, seller);

        Long adminId() {
            Long adminId = jdbcTemplate.queryForObject(
                    "select id from t_user where username = ?", Long.class, outsider.getUsername());
            jdbcTemplate.update("update t_user set role = 'ADMIN' where id = ?", adminId);
            return adminId;
        }

        Review review(int score) {
            return submit(order.getId(), buyer.getId(), seller.getId(), score);
        }

        Review sellerReview(int score) {
            return submit(order.getId(), seller.getId(), buyer.getId(), score);
        }
    }

    private Review submit(Long orderId, Long fromUserId, Long expectToUserId, int score) {
        ReviewSubmitReq request = new ReviewSubmitReq();
        request.setScore(score);
        request.setContent("申诉用例评价");
        Review review = reviewService.submit(orderId, fromUserId, request);
        assertEquals(expectToUserId, review.getToUserId());
        return review;
    }

    private TradeOrder completedOrder(User buyer, User seller) {
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        walletService.recharge(seller.getId(), new BigDecimal("100.00"));
        PublishReq request = new PublishReq();
        request.setTitle("评价申诉测试");
        request.setDescription("S6 申诉流程用例");
        request.setPrice(new BigDecimal("10.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request, java.util.UUID.randomUUID());
        TradeOrder order = orderRepository.findByPostId(post.getId()).orElseThrow();
        orderService.accept(order.getId(), seller.getId());
        orderService.deliver(order.getId(), seller.getId(), DeliveryFixtures.online());
        orderService.confirm(order.getId(), buyer.getId());
        return orderRepository.findById(order.getId()).orElseThrow();
    }

    private User register(String prefix) {
        return userService.register(prefix + "_" + System.nanoTime(), "123456", "123456", "申诉用户");
    }
}
