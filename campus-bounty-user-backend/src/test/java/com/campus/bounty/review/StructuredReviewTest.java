package com.campus.bounty.review;

import com.campus.bounty.common.BizException;
import com.campus.bounty.review.dto.ReviewSubmitReq;
import com.campus.bounty.review.dto.ReviewView;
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
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
class StructuredReviewTest {
    @Autowired
    ReviewService reviewService;
    @Autowired
    ReviewRepository reviewRepository;
    @Autowired
    TradePostService postService;
    @Autowired
    TradeOrderService orderService;
    @Autowired
    TradeOrderRepository orderRepository;
    @Autowired
    WalletService walletService;
    @Autowired
    UserService userService;
    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void review_records_star_and_three_sub_scores_and_tags() {
        User buyer = register("structured_buyer");
        User seller = register("structured_seller");
        TradeOrder order = completedOrder(buyer, seller);

        Review saved = reviewService.submit(order.getId(), buyer.getId(),
                req(5, 5, 4, 5, List.of("准时", "专业"), null, "交付很快"));

        assertEquals(5, saved.getScore());
        assertEquals(5, saved.getScoreQuality());
        assertEquals(4, saved.getScoreSpeed());
        assertEquals(5, saved.getScoreAttitude());
        assertEquals("准时,专业", saved.getTags());
        assertEquals(ReviewStatus.VISIBLE, saved.getStatus());
        assertEquals(0, saved.getWeight().compareTo(new BigDecimal("1.00")));
        assertEquals(seller.getId(), saved.getToUserId());
    }

    @Test
    void score_is_mandatory_and_within_one_to_five() {
        User buyer = register("structured_range_buyer");
        User seller = register("structured_range_seller");
        TradeOrder order = completedOrder(buyer, seller);

        ReviewSubmitReq missing = req(5, null, null, null, null, null, "忘了打星");
        missing.setScore(null);
        assertThrows(BizException.class,
                () -> reviewService.submit(order.getId(), buyer.getId(), missing));
        assertThrows(BizException.class, () -> reviewService.submit(order.getId(), buyer.getId(),
                req(6, null, null, null, null, null, "六星")));
        assertThrows(BizException.class, () -> reviewService.submit(order.getId(), buyer.getId(),
                req(0, null, null, null, null, null, "零星")));
    }

    @Test
    void partial_sub_scores_are_rejected() {
        User buyer = register("structured_partial_buyer");
        User seller = register("structured_partial_seller");
        TradeOrder order = completedOrder(buyer, seller);

        // 只填一项子分：默默按均值补齐会造出一个用户从没打过的分数
        assertThrows(BizException.class, () -> reviewService.submit(order.getId(), buyer.getId(),
                req(4, 5, null, null, null, null, "只填了质量")));
        assertThrows(BizException.class, () -> reviewService.submit(order.getId(), buyer.getId(),
                req(4, 5, 4, null, null, null, "漏了沟通")));
        // 全空则合法
        Review none = reviewService.submit(order.getId(), buyer.getId(),
                req(4, null, null, null, null, null, "只打综合分"));
        assertNull(none.getScoreQuality());
    }

    @Test
    void star_only_review_is_allowed_with_empty_content() {
        User buyer = register("structured_star_buyer");
        User seller = register("structured_star_seller");
        TradeOrder order = completedOrder(buyer, seller);

        Review blank = reviewService.submit(order.getId(), buyer.getId(),
                req(5, null, null, null, null, null, "   "));
        Review absent = reviewService.submit(order.getId(), seller.getId(),
                req(4, null, null, null, null, null, null));

        // content 列是 NOT NULL，纯打星写空串而不是 NULL
        assertEquals("", blank.getContent());
        assertEquals("", absent.getContent());
        assertEquals(5, blank.getScore());
    }

    @Test
    void images_are_stored_as_uploaded_paths() {
        User buyer = register("structured_image_buyer");
        User seller = register("structured_image_seller");
        TradeOrder order = completedOrder(buyer, seller);

        Review saved = reviewService.submit(order.getId(), buyer.getId(),
                req(5, null, null, null, null,
                        List.of("/uploads/a.jpg", "/uploads/b.png"), "有图"));
        assertEquals("/uploads/a.jpg,/uploads/b.png", saved.getImages());

        // 外链会把评价墙变成任意图床的跳板
        assertThrows(BizException.class, () -> reviewService.submit(order.getId(), seller.getId(),
                req(5, null, null, null, null, List.of("https://evil.example.com/x.png"), "外链")));
    }

    @Test
    void too_many_images_and_overlong_tag_are_rejected() {
        User buyer = register("structured_limit_buyer");
        User seller = register("structured_limit_seller");
        TradeOrder order = completedOrder(buyer, seller);

        List<String> tooMany = new ArrayList<>();
        for (int index = 0; index < 10; index++) {
            tooMany.add("/uploads/" + index + ".jpg");
        }
        assertThrows(BizException.class, () -> reviewService.submit(order.getId(), buyer.getId(),
                req(5, null, null, null, null, tooMany, "图太多")));
        assertThrows(BizException.class, () -> reviewService.submit(order.getId(), seller.getId(),
                req(5, null, null, null, List.of("这个标签名字实在是太长了"), null, "标签过长")));
    }

    @Test
    void legacy_review_has_null_score_and_is_marked_unscored() {
        User buyer = register("legacy_buyer");
        User seller = register("legacy_seller");
        TradeOrder order = completedOrder(buyer, seller);

        // 模拟 S6 之前入库的一句话评价：只有正文，没有 score。
        // 不用裸 SQL：H2 按实体建的 reply_edit_count 是 NOT NULL 但没有 MySQL 那句 DEFAULT 0，
        // 裸插会在无关列上失败，掩盖本用例真正要验的东西
        Review legacy = new Review();
        legacy.setOrderId(order.getId());
        legacy.setFromUserId(buyer.getId());
        legacy.setToUserId(seller.getId());
        legacy.setContent("老数据没有星级");
        legacy.setScore(null);
        reviewRepository.save(legacy);

        List<ReviewView> wall = reviewService.ofUser(seller.getId());
        assertEquals(1, wall.size());
        assertFalse(wall.get(0).isScored(), "历史评价不该被当成打过星");
        assertNull(wall.get(0).getScore());
        assertTrue(reviewRepository.findById(wall.get(0).getId()).orElseThrow().getScore() == null);
    }

    @Test
    void user_view_hides_weight_and_flags() {
        User buyer = register("privacy_buyer");
        User seller = register("privacy_seller");
        TradeOrder order = completedOrder(buyer, seller);
        Review saved = reviewService.submit(order.getId(), buyer.getId(),
                req(2, null, null, null, null, null, "一般"));
        jdbcTemplate.update("update t_review set weight = 0.50, flags = 'STAR_ONLY' where id = ?", saved.getId());

        // 泄漏的判定标准就是「视图类里有没有这个字段」——有字段迟早会被序列化带出去，
        // 所以这里不需要绕一圈 JSON
        Set<String> exposed = Arrays.stream(ReviewView.class.getDeclaredFields())
                .map(Field::getName).collect(Collectors.toSet());

        assertFalse(exposed.contains("weight"), "可信度乘子是内部治理依据，不发给普通用户");
        assertFalse(exposed.contains("flags"), "异常信号只有管理端该看到");
        assertFalse(exposed.contains("scoreQuality"), "子分对外只展示综合分");
        assertEquals(2, reviewService.ofUser(seller.getId()).get(0).getScore().intValue());
    }

    private ReviewSubmitReq req(Integer score, Integer quality, Integer speed, Integer attitude,
                                List<String> tags, List<String> images, String content) {
        ReviewSubmitReq request = new ReviewSubmitReq();
        request.setScore(score);
        request.setScoreQuality(quality);
        request.setScoreSpeed(speed);
        request.setScoreAttitude(attitude);
        request.setTags(tags);
        request.setImages(images);
        request.setContent(content);
        return request;
    }

    private TradeOrder completedOrder(User buyer, User seller) {
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        PublishReq request = new PublishReq();
        request.setTitle("结构化评价测试");
        request.setDescription("用于 S6 评价表单的用例");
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
        return userService.register(username, "123456", "123456", "结构化评价用户");
    }
}
