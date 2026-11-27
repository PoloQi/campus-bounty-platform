package com.campus.bounty.credit;

import com.campus.bounty.common.BizException;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class CreditEntitlementTest {
    @Autowired
    FulfilService fulfilService;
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

    @ParameterizedTest
    @CsvSource({
            "12.0, 5, 800.00, true",
            "9.5,  3, 100.00, true",
            "5.9,  2,  50.00, false",
            "2.9,  1,  30.00, false",
            "-1.0, 1,  20.00, false",
    })
    void entitlement_matrix_by_tier(String points, int concurrent, String cap, boolean jury) {
        FulfilTier tier = FulfilTier.of(new BigDecimal(points));

        assertEquals(concurrent, tier.concurrentOrders(), points + " 分档的并发上限");
        assertEquals(0, tier.publishCap().compareTo(new BigDecimal(cap)), points + " 分档的发布额度");
        assertEquals(jury, tier.juryAllowed(), points + " 分档的陪审资格");
    }

    @Test
    void missing_snapshot_row_is_treated_as_top_tier() {
        // 缺行是迁移覆盖问题，不是劣迹。按最低档处理会凭空限掉老用户的单
        FulfilTier tier = FulfilTier.of(null);

        assertEquals(FulfilTier.EXCELLENT, tier);
        assertEquals(5, tier.concurrentOrders());
    }

    @Test
    void seller_at_six_points_can_only_hold_three_orders() {
        User seller = register("cap_seller");
        User buyer = register("cap_buyer");
        setPoints(seller, "6.0");

        for (int index = 0; index < 3; index++) {
            orderService.accept(newOrder(buyer, seller).getId(), seller.getId());
        }

        TradeOrder fourth = newOrder(buyer, seller);
        BizException rejected = assertThrows(BizException.class,
                () -> orderService.accept(fourth.getId(), seller.getId()));
        assertTrue(rejected.getMessage().contains("3"), "提示要带上上限，否则用户只能猜：" + rejected.getMessage());
    }

    @Test
    void blocked_seller_cannot_accept_orders_over_twenty_yuan() {
        User seller = register("blocked_seller");
        User buyer = register("blocked_buyer");
        setPoints(seller, "-1.0");

        TradeOrder expensive = newOrder(buyer, seller, "30.00");
        assertThrows(BizException.class, () -> orderService.accept(expensive.getId(), seller.getId()));
    }

    @Test
    void blocked_seller_can_still_accept_exactly_twenty_yuan() {
        User seller = register("boundary_seller");
        User buyer = register("boundary_buyer");
        setPoints(seller, "-1.0");

        // 边界是「≤20」而不是「<20」，写成小于会让 20 元这一档莫名接不了
        orderService.accept(newOrder(buyer, seller, "20.00").getId(), seller.getId());

        assertEquals(1, activeAsSeller(seller.getId()));
    }

    @Test
    void disputed_orders_still_count_against_the_capacity() {
        User seller = register("disputed_seller");
        User buyer = register("disputed_buyer");
        setPoints(seller, "0.0");
        TradeOrder order = newOrder(buyer, seller);
        orderService.accept(order.getId(), seller.getId());
        jdbcTemplate.update("update trade_order set status = 'DISPUTED' where id = ?", order.getId());

        // 争议中的单子还占着这个人的产能，漏算等于给吵架的人多发额度
        assertEquals(1, activeAsSeller(seller.getId()));
        assertThrows(BizException.class, () -> orderService.accept(newOrder(buyer, seller).getId(), seller.getId()));
    }

    @Test
    void publishing_over_the_tier_cap_is_rejected() {
        User publisher = register("publish_cap");
        setPoints(publisher, "0.0");

        PublishReq request = new PublishReq();
        request.setTitle("超额度悬赏");
        request.setDescription("发布额度联动用例");
        request.setPrice(new BigDecimal("80.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        walletService.recharge(publisher.getId(), new BigDecimal("500.00"));

        assertThrows(BizException.class, () -> postService.publish(publisher.getId(), request, java.util.UUID.randomUUID()));
    }

    @Test
    void entitlement_check_never_touches_the_wallet() {
        User seller = register("wallet_free_seller");
        User buyer = register("wallet_free_buyer");
        setPoints(seller, "-5.0");
        BigDecimal before = walletService.getOrCreate(seller.getId()).getBalance();

        assertThrows(BizException.class,
                () -> orderService.accept(newOrder(buyer, seller, "30.00").getId(), seller.getId()));

        // 限单只是不给接单，不能顺手扣钱——那等于平台罚款
        assertEquals(0, walletService.getOrCreate(seller.getId()).getBalance().compareTo(before));
    }

    private long activeAsSeller(Long sellerId) {
        return orderRepository.countActiveAsSeller(sellerId);
    }

    private void setPoints(User user, String points) {
        jdbcTemplate.update("update t_user_credit set fulfil_points = ? where user_id = ?", points, user.getId());
    }

    private TradeOrder newOrder(User buyer, User seller) {
        return newOrder(buyer, seller, "10.00");
    }

    private TradeOrder newOrder(User buyer, User seller, String price) {
        walletService.recharge(buyer.getId(), new BigDecimal("500.00"));
        PublishReq request = new PublishReq();
        request.setTitle("额度用例 " + price);
        request.setDescription("接单上限联调用例");
        request.setPrice(new BigDecimal(price));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request, java.util.UUID.randomUUID());
        return orderRepository.findByPostId(post.getId()).orElseThrow();
    }

    private User register(String username) {
        return userService.register(username + "_" + System.nanoTime(), "123456", "123456", "权益用户");
    }
}
