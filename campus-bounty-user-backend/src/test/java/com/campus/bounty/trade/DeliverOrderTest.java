package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;
import com.campus.bounty.config.JwtUtil;
import com.campus.bounty.support.DeliveryFixtures;
import com.campus.bounty.trade.dto.DeliverReq;
import com.campus.bounty.trade.dto.DeliveryView;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class DeliverOrderTest {
    @LocalServerPort int port;
    @Autowired TestRestTemplate rest;
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired DeliveryRepository deliveryRepository;
    @Autowired WalletService walletService;
    @Autowired UserService userService;
    @Autowired JwtUtil jwtUtil;
    @Autowired JdbcTemplate jdbcTemplate;

    @Test
    void deliver_moves_to_confirming_and_keeps_reward_frozen() {
        User buyer = register("deliver_buyer");
        User seller = register("deliver_seller");
        TradeOrder order = newInProgressOrder(buyer, seller, "交付成功");

        TradeOrder delivered = orderService.deliver(order.getId(), seller.getId(), DeliveryFixtures.online());

        assertEquals(OrderStatus.CONFIRMING, delivered.getStatus());
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getFrozen()
                .compareTo(new BigDecimal("5.00")));
        assertEquals(1, deliveryRepository.countByOrderId(order.getId()));
        assertNotNull(deliveryRepository.findTopByOrderIdOrderByIdDesc(order.getId())
                .orElseThrow().getDigest());
    }

    @Test
    void deliver_rejects_non_seller_without_changing_status() {
        User buyer = register("deliver_other_buyer");
        User seller = register("deliver_other_seller");
        User other = register("deliver_other_user");
        TradeOrder order = newInProgressOrder(buyer, seller, "禁止他人交付");

        assertThrows(BizException.class, () -> orderService.deliver(order.getId(), other.getId(),
                DeliveryFixtures.online()));

        assertEquals(OrderStatus.IN_PROGRESS,
                orderRepository.findById(order.getId()).orElseThrow().getStatus());
    }

    @Test
    void deliver_rejects_repeated_delivery() {
        User buyer = register("deliver_repeat_buyer");
        User seller = register("deliver_repeat_seller");
        TradeOrder order = newInProgressOrder(buyer, seller, "禁止重复交付");
        orderService.deliver(order.getId(), seller.getId(), DeliveryFixtures.online());

        assertThrows(BizException.class,
                () -> orderService.deliver(order.getId(), seller.getId(), DeliveryFixtures.online()));

        assertEquals(OrderStatus.CONFIRMING,
                orderRepository.findById(order.getId()).orElseThrow().getStatus());
        assertEquals(1, deliveryRepository.countByOrderId(order.getId()));
    }

    // AC-S4-04：不带凭证调用交付接口必须业务失败，且订单状态不变
    @Test
    void deliver_without_evidence_is_rejected() {
        User buyer = register("deliver_note_buyer");
        User seller = register("deliver_note_seller");
        TradeOrder order = newInProgressOrder(buyer, seller, "无凭证不可交付");

        DeliverReq blankNote = new DeliverReq(DeliveryMode.ONLINE, "   ",
                List.of("https://img.example.com/x.png"), List.of());
        assertThrows(BizException.class,
                () -> orderService.deliver(order.getId(), seller.getId(), blankNote));

        DeliverReq noAttachment = new DeliverReq(DeliveryMode.ONLINE, "已完成", List.of(), List.of());
        assertThrows(BizException.class,
                () -> orderService.deliver(order.getId(), seller.getId(), noAttachment));

        assertEquals(OrderStatus.IN_PROGRESS,
                orderRepository.findById(order.getId()).orElseThrow().getStatus());
        assertEquals(0, deliveryRepository.countByOrderId(order.getId()));
    }

    @Test
    void offline_delivery_issues_six_digit_code_visible_only_to_seller() {
        User buyer = register("deliver_code_buyer");
        User seller = register("deliver_code_seller");
        TradeOrder order = newInProgressOrder(buyer, seller, "线下核销码");
        orderService.deliver(order.getId(), seller.getId(), DeliveryFixtures.offline());

        Delivery stored = deliveryRepository.findTopByOrderIdOrderByIdDesc(order.getId()).orElseThrow();
        assertTrue(stored.getVerifyCode().matches("\\d{6}"));
        assertNotNull(stored.getVerifyExpireAt());

        DeliveryView sellerView = orderService.deliveryView(order.getId(), seller.getId());
        assertEquals(stored.getVerifyCode(), sellerView.getVerifyCode());

        DeliveryView buyerView = orderService.deliveryView(order.getId(), buyer.getId());
        // 买家必须由对方当面告知，接口不能把码吐给买家
        assertNull(buyerView.getVerifyCode());
        assertEquals(DeliveryMode.OFFLINE, buyerView.getMode());
    }

    // AC-S4-05：正确核销码 → 订单 COMPLETED 且卖家入账
    @Test
    void correct_code_completes_order_and_pays_seller() {
        User buyer = register("deliver_ok_buyer");
        User seller = register("deliver_ok_seller");
        TradeOrder order = newInProgressOrder(buyer, seller, "核销成功");
        orderService.deliver(order.getId(), seller.getId(), DeliveryFixtures.offline());
        String code = deliveryRepository.findTopByOrderIdOrderByIdDesc(order.getId())
                .orElseThrow().getVerifyCode();

        TradeOrder completed = orderService.verifyCode(order.getId(), buyer.getId(), code);

        assertEquals(OrderStatus.COMPLETED, completed.getStatus());
        assertNotNull(completed.getConfirmedAt());
        assertNotNull(deliveryRepository.findTopByOrderIdOrderByIdDesc(order.getId())
                .orElseThrow().getVerifiedAt());
        assertEquals(0, walletService.getOrCreate(seller.getId()).getBalance()
                .compareTo(new BigDecimal("5.00")));
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getFrozen()
                .compareTo(BigDecimal.ZERO));
    }

    @Test
    void wrong_code_is_rejected_and_counted() {
        User buyer = register("deliver_bad_buyer");
        User seller = register("deliver_bad_seller");
        TradeOrder order = newInProgressOrder(buyer, seller, "核销失败");
        orderService.deliver(order.getId(), seller.getId(), DeliveryFixtures.offline());
        String code = deliveryRepository.findTopByOrderIdOrderByIdDesc(order.getId())
                .orElseThrow().getVerifyCode();
        String wrong = code.equals("000000") ? "111111" : "000000";

        assertThrows(BizException.class, () -> orderService.verifyCode(order.getId(), buyer.getId(), wrong));

        assertEquals(OrderStatus.CONFIRMING,
                orderRepository.findById(order.getId()).orElseThrow().getStatus());
        // 失败计数用独立事务提交，回滚不会把它抹掉
        assertEquals(1, deliveryRepository.findTopByOrderIdOrderByIdDesc(order.getId())
                .orElseThrow().getVerifyFailCount());
    }

    @Test
    void exhausted_attempts_block_further_verification() {
        User buyer = register("deliver_exhaust_buyer");
        User seller = register("deliver_exhaust_seller");
        TradeOrder order = newInProgressOrder(buyer, seller, "猜码上限");
        orderService.deliver(order.getId(), seller.getId(), DeliveryFixtures.offline());
        String code = deliveryRepository.findTopByOrderIdOrderByIdDesc(order.getId())
                .orElseThrow().getVerifyCode();
        String wrong = code.equals("000000") ? "111111" : "000000";

        for (int i = 0; i < 5; i++) {
            assertThrows(BizException.class, () -> orderService.verifyCode(order.getId(), buyer.getId(), wrong));
        }
        // 即使猜对了也不放行，必须走申诉
        assertThrows(BizException.class, () -> orderService.verifyCode(order.getId(), buyer.getId(), code));
        assertEquals(OrderStatus.CONFIRMING,
                orderRepository.findById(order.getId()).orElseThrow().getStatus());
    }

    @Test
    void expired_code_is_rejected() {
        User buyer = register("deliver_expire_buyer");
        User seller = register("deliver_expire_seller");
        TradeOrder order = newInProgressOrder(buyer, seller, "核销码过期");
        orderService.deliver(order.getId(), seller.getId(), DeliveryFixtures.offline());
        String code = deliveryRepository.findTopByOrderIdOrderByIdDesc(order.getId())
                .orElseThrow().getVerifyCode();
        jdbcTemplate.update("update t_delivery set verify_expire_at = ? where order_id = ?",
                LocalDateTime.now().minusMinutes(1), order.getId());

        assertThrows(BizException.class, () -> orderService.verifyCode(order.getId(), buyer.getId(), code));
        assertEquals(OrderStatus.CONFIRMING,
                orderRepository.findById(order.getId()).orElseThrow().getStatus());
    }

    // 线下交付不能用"点确认"绕过核销，否则核销码就成了摆设
    @Test
    void offline_delivery_cannot_be_confirmed_without_code() {
        User buyer = register("deliver_bypass_buyer");
        User seller = register("deliver_bypass_seller");
        TradeOrder order = newInProgressOrder(buyer, seller, "禁止绕过核销");
        orderService.deliver(order.getId(), seller.getId(), DeliveryFixtures.offline());

        assertThrows(BizException.class, () -> orderService.confirm(order.getId(), buyer.getId()));
        assertEquals(OrderStatus.CONFIRMING,
                orderRepository.findById(order.getId()).orElseThrow().getStatus());
    }

    @Test
    void online_delivery_confirms_directly() {
        User buyer = register("deliver_online_buyer");
        User seller = register("deliver_online_seller");
        TradeOrder order = newInProgressOrder(buyer, seller, "线上直接确认");
        orderService.deliver(order.getId(), seller.getId(), DeliveryFixtures.online());

        TradeOrder completed = orderService.confirm(order.getId(), buyer.getId());

        assertEquals(OrderStatus.COMPLETED, completed.getStatus());
        assertNull(deliveryRepository.findTopByOrderIdOrderByIdDesc(order.getId())
                .orElseThrow().getVerifyCode());
    }

    @Test
    void authenticated_seller_can_deliver_over_http() {
        User buyer = register("deliver_http_buyer");
        User seller = register("deliver_http_seller");
        TradeOrder order = newInProgressOrder(buyer, seller, "HTTP交付");
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(jwtUtil.generate(seller.getId(), seller.getUsername()));
        headers.setContentType(MediaType.APPLICATION_JSON);

        Map<String, Object> body = Map.of(
                "mode", "ONLINE",
                "note", "已按要求完成，附截图",
                "images", List.of("https://img.example.com/proof-1.png"));
        ResponseEntity<Map> response = rest.postForEntity(
                "http://localhost:" + port + "/api/trade/orders/" + order.getId() + "/deliver",
                new HttpEntity<>(body, headers), Map.class);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(0, ((Number) response.getBody().get("code")).intValue());
        Map<String, Object> data = (Map<String, Object>) response.getBody().get("data");
        assertEquals("CONFIRMING", data.get("status"));
    }

    @Test
    void http_deliver_without_evidence_is_rejected() {
        User buyer = register("deliver_http_bad_buyer");
        User seller = register("deliver_http_bad_seller");
        TradeOrder order = newInProgressOrder(buyer, seller, "HTTP无凭证");
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(jwtUtil.generate(seller.getId(), seller.getUsername()));
        headers.setContentType(MediaType.APPLICATION_JSON);

        ResponseEntity<Map> response = rest.postForEntity(
                "http://localhost:" + port + "/api/trade/orders/" + order.getId() + "/deliver",
                new HttpEntity<>(Map.of("mode", "ONLINE", "note", "已完成"), headers), Map.class);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertTrue(((Number) response.getBody().get("code")).intValue() != 0);
        assertEquals(OrderStatus.IN_PROGRESS,
                orderRepository.findById(order.getId()).orElseThrow().getStatus());
    }

    private TradeOrder newInProgressOrder(User buyer, User seller, String title) {
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("交付测试描述");
        request.setPrice(new BigDecimal("5.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder order = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        return orderService.accept(order.getId(), seller.getId());
    }

    private User register(String username) {
        return userService.register(username, "123456", "123456", "交付测试");
    }
}
