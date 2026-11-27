package com.campus.bounty.support;

import com.campus.bounty.review.Review;
import com.campus.bounty.review.ReviewService;
import com.campus.bounty.review.dto.ReviewSubmitReq;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 评价用例的公共夹具：造一对用户、一笔已完成订单、一条评价。
 *
 * <p>抽出来的原因不是「少写几行」，而是这条链路有个容易被抄错的细节——
 * 买家必须<b>先当过一次卖家</b>，否则 NEW_REVIEWER 信号会先触发，
 * 用例测的就不是它想测的东西了。
 */
public class ReviewFlowFixture {
    private static final AtomicLong SEQUENCE = new AtomicLong();

    private final UserService userService;
    private final WalletService walletService;
    private final TradePostService postService;
    private final TradeOrderService orderService;
    private final TradeOrderRepository orderRepository;
    private final ReviewService reviewService;

    public ReviewFlowFixture(UserService userService, WalletService walletService,
                             TradePostService postService, TradeOrderService orderService,
                             TradeOrderRepository orderRepository, ReviewService reviewService) {
        this.userService = userService;
        this.walletService = walletService;
        this.postService = postService;
        this.orderService = orderService;
        this.orderRepository = orderRepository;
        this.reviewService = reviewService;
    }

    public User user(String prefix) {
        return userService.register(prefix + SEQUENCE.incrementAndGet(), "123456", "123456", "评价夹具");
    }

    public User seller(String prefix) {
        return user(prefix);
    }

    /** 造一笔买家→卖家的已完成订单 */
    public TradeOrder completedOrder(User buyer, User seller) {
        walletService.recharge(buyer.getId(), new BigDecimal("500.00"));
        TradeOrder order = order(publish(buyer, "夹具订单"));
        orderService.accept(order.getId(), seller.getId());
        orderService.deliver(order.getId(), seller.getId(), DeliveryFixtures.online());
        orderService.confirm(order.getId(), buyer.getId());
        return orderRepository.findById(order.getId()).orElseThrow();
    }

    /** 让买家先作为服务方完成一笔，从而不触发 NEW_REVIEWER */
    public User experiencedBuyer(User seller) {
        User buyer = user("fx_buyer");
        walletService.recharge(seller.getId(), new BigDecimal("500.00"));
        TradeOrder helper = order(publish(seller, "夹具垫单"));
        orderService.accept(helper.getId(), buyer.getId());
        orderService.deliver(helper.getId(), buyer.getId(), DeliveryFixtures.online());
        orderService.confirm(helper.getId(), seller.getId());
        return buyer;
    }

    public Review review(User buyer, User seller, int score, String content) {
        TradeOrder order = completedOrder(buyer, seller);
        ReviewSubmitReq request = new ReviewSubmitReq();
        request.setScore(score);
        request.setContent(content);
        return reviewService.submit(order.getId(), buyer.getId(), request);
    }

    /** 便捷版：自动配一个「交付过」的买家，只关心卖家侧结果 */
    public Review reviewAsTrustedBuyer(User seller, int score, String content) {
        return review(experiencedBuyer(seller), seller, score, content);
    }

    private TradePost publish(User publisher, String title) {
        PublishReq request = new PublishReq();
        request.setTitle(title + " " + SEQUENCE.incrementAndGet());
        request.setDescription("S6 评价用例夹具");
        request.setPrice(new BigDecimal("10.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        return postService.publish(publisher.getId(), request, UUID.randomUUID());
    }

    private TradeOrder order(TradePost post) {
        return orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED).orElseThrow();
    }
}
