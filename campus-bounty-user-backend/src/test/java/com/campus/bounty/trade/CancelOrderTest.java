package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;
import com.campus.bounty.config.JwtUtil;
import com.campus.bounty.trade.dto.PostView;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletAccount;
import com.campus.bounty.wallet.WalletService;
import com.campus.bounty.support.DeliveryFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class CancelOrderTest {
    @LocalServerPort int port;
    @Autowired TestRestTemplate rest;
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired TradePostRepository postRepository;
    @Autowired WalletService walletService;
    @Autowired UserService userService;
    @Autowired JwtUtil jwtUtil;

    @Test
    void cancel_pending_unfreezes_reward_and_closes_post() {
        User buyer = register("cancel_pending_buyer");
        TradeOrder order = newPendingOrder(buyer, "取消待接单悬赏");

        TradeOrder cancelled = orderService.cancel(order.getId(), buyer.getId());

        assertCancelledAndRefunded(buyer, order, cancelled);
        assertTrue(walletService.logs(buyer.getId()).stream().anyMatch(log ->
                log.getType().equals("UNFREEZE")
                        && log.getOrderId().equals(order.getId())
                        && log.getAmount().compareTo(new BigDecimal("40.00")) == 0
                        && log.getBalanceAfter().compareTo(new BigDecimal("100.00")) == 0));
    }

    @Test
    void cancel_refunds_a_buyer_at_the_legacy_balance_limit() {
        User buyer = register("cancel_capacity_buyer");
        TradeOrder order = newPendingOrder(buyer, "退款超过旧余额上限");
        walletService.recharge(buyer.getId(), new BigDecimal("99999939.99"));

        orderService.cancel(order.getId(), buyer.getId());

        assertEquals(OrderStatus.CANCELLED, orderRepository.findById(order.getId()).orElseThrow().getStatus());
        var wallet = walletService.getOrCreate(buyer.getId());
        assertEquals(0, wallet.getFrozen().compareTo(BigDecimal.ZERO));
        BigDecimal expectedBalance = new BigDecimal("100000039.99");
        assertEquals(0, wallet.getBalance().compareTo(expectedBalance));
        var refund = walletService.logs(buyer.getId()).get(0);
        assertEquals("UNFREEZE", refund.getType());
        assertEquals(order.getId(), refund.getOrderId());
        assertEquals(0, refund.getBalanceAfter().compareTo(expectedBalance));
    }

    @Test
    void detail_returns_cancelled_order_after_cancellation() {
        User buyer = register("cancel_detail_buyer");
        TradeOrder order = newPendingOrder(buyer, "取消后查看详情");
        orderService.cancel(order.getId(), buyer.getId());

        PostView detail = postService.detail(order.getPostId());

        assertEquals(OrderStatus.CANCELLED, detail.getOrder().getStatus());
    }

    @Test
    void cancel_in_progress_unfreezes_reward_and_closes_post() {
        User buyer = register("cancel_progress_buyer");
        User seller = register("cancel_progress_seller");
        TradeOrder order = newPendingOrder(buyer, "取消进行中悬赏");
        orderService.accept(order.getId(), seller.getId());

        TradeOrder cancelled = orderService.cancel(order.getId(), buyer.getId());

        // 进行中取消有违约金：买家不再拿回全额，卖家得到 10%
        assertCancelledAndClosed(order, cancelled);
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getBalance()
                .compareTo(new BigDecimal("96.00")));
        assertEquals(0, walletService.getOrCreate(seller.getId()).getBalance()
                .compareTo(new BigDecimal("4.00")));
    }

    @Test
    void in_progress_cancel_pays_ten_percent_penalty_to_seller() {
        User buyer = register("cancel_penalty_buyer");
        User seller = register("cancel_penalty_seller");
        TradeOrder order = newPendingOrder(buyer, "进行中取消付违约金");
        orderService.accept(order.getId(), seller.getId());

        TradeOrder cancelled = orderService.cancel(order.getId(), buyer.getId(), "临时有事");

        // 40 元订单：违约金 4 元给卖家，其余 36 元退回买家
        assertEquals(OrderStatus.CANCELLED, cancelled.getStatus());
        assertEquals("BUYER", cancelled.getCancelBy());
        assertEquals("临时有事", cancelled.getCancelReason());
        assertNotNull(cancelled.getCancelledAt());
        assertEquals(0, cancelled.getCancelPenalty().compareTo(new BigDecimal("4.00")));
        assertEquals(0, walletService.getOrCreate(seller.getId()).getBalance()
                .compareTo(new BigDecimal("4.00")));
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getBalance()
                .compareTo(new BigDecimal("96.00")));
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getFrozen().compareTo(BigDecimal.ZERO));
    }

    @Test
    void pending_cancel_charges_no_penalty() {
        User buyer = register("cancel_no_penalty_buyer");
        TradeOrder order = newPendingOrder(buyer, "待接单取消无违约金");

        TradeOrder cancelled = orderService.cancel(order.getId(), buyer.getId(), "改主意了");

        assertEquals(0, cancelled.getCancelPenalty().compareTo(BigDecimal.ZERO));
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getBalance()
                .compareTo(new BigDecimal("100.00")));
    }

    @Test
    void seller_cancel_is_still_rejected() {
        User buyer = register("cancel_seller_reject_buyer");
        User seller = register("cancel_seller_reject_seller");
        TradeOrder order = newPendingOrder(buyer, "卖家不能取消");
        orderService.accept(order.getId(), seller.getId());

        assertThrows(BizException.class, () -> orderService.cancel(order.getId(), seller.getId(), "不想做了"));

        TradeOrder reloaded = orderRepository.findById(order.getId()).orElseThrow();
        assertEquals(OrderStatus.IN_PROGRESS, reloaded.getStatus());
        assertNull(reloaded.getCancelBy());
        assertEquals(0, walletService.getOrCreate(seller.getId()).getBalance().compareTo(BigDecimal.ZERO));
    }

    @Test
    void cancel_rejects_non_buyer_without_refund() {
        User buyer = register("cancel_other_buyer");
        User other = register("cancel_other_user");
        TradeOrder order = newPendingOrder(buyer, "禁止他人取消");

        assertThrows(BizException.class, () -> orderService.cancel(order.getId(), other.getId()));

        assertEquals(OrderStatus.PENDING, orderRepository.findById(order.getId()).orElseThrow().getStatus());
        assertEquals(PostStatus.OPEN, postRepository.findById(order.getPostId()).orElseThrow().getStatus());
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getFrozen()
                .compareTo(new BigDecimal("40.00")));
    }

    @Test
    void cancel_rejects_confirming_order_without_refund() {
        User buyer = register("cancel_confirming_buyer");
        User seller = register("cancel_confirming_seller");
        TradeOrder order = newPendingOrder(buyer, "待确认禁止取消");
        orderService.accept(order.getId(), seller.getId());
        orderService.deliver(order.getId(), seller.getId(), DeliveryFixtures.online());

        assertThrows(BizException.class, () -> orderService.cancel(order.getId(), buyer.getId()));

        assertEquals(OrderStatus.CONFIRMING,
                orderRepository.findById(order.getId()).orElseThrow().getStatus());
        assertEquals(PostStatus.LOCKED, postRepository.findById(order.getPostId()).orElseThrow().getStatus());
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getFrozen()
                .compareTo(new BigDecimal("40.00")));
    }

    @Test
    void cancel_rejects_repeated_cancellation_without_duplicate_refund() {
        User buyer = register("cancel_repeat_buyer");
        TradeOrder order = newPendingOrder(buyer, "禁止重复取消");
        orderService.cancel(order.getId(), buyer.getId());

        assertThrows(BizException.class, () -> orderService.cancel(order.getId(), buyer.getId()));

        // 只看可用账户：双分录下解冻还会写一条 FROZEN 的负数腿，
        // 用账户过滤才能准确表达"钱只退回了一次"
        assertEquals(1, walletService.logs(buyer.getId()).stream()
                .filter(log -> log.getType().equals("UNFREEZE")
                        && log.getAccount() == WalletAccount.AVAILABLE)
                .count());
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getBalance()
                .compareTo(new BigDecimal("100.00")));
    }

    @Test
    void authenticated_buyer_can_cancel_over_http() {
        User buyer = register("cancel_http_buyer");
        TradeOrder order = newPendingOrder(buyer, "HTTP取消");
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(jwtUtil.generate(buyer.getId(), buyer.getUsername()));

        ResponseEntity<Map> response = rest.postForEntity(
                "http://localhost:" + port + "/api/trade/orders/" + order.getId() + "/cancel",
                new HttpEntity<>(headers), Map.class);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(0, ((Number) response.getBody().get("code")).intValue());
        Map<String, Object> data = (Map<String, Object>) response.getBody().get("data");
        assertEquals("CANCELLED", data.get("status"));
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getBalance()
                .compareTo(new BigDecimal("100.00")));
    }

    /** 前端无请求体时现在统一发 {}，这条守住 @RequestBody(required=false) 的兼容。 */
    @Test
    void authenticated_buyer_can_cancel_with_empty_json_body() {
        User buyer = register("cancel_json_buyer");
        TradeOrder order = newPendingOrder(buyer, "JSON 空包体取消");
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(jwtUtil.generate(buyer.getId(), buyer.getUsername()));
        headers.setContentType(MediaType.APPLICATION_JSON);

        ResponseEntity<Map> response = rest.exchange(
                "http://localhost:" + port + "/api/trade/orders/" + order.getId() + "/cancel",
                HttpMethod.POST, new HttpEntity<>("{}", headers), Map.class);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(0, ((Number) response.getBody().get("code")).intValue());
        assertEquals(OrderStatus.CANCELLED, orderRepository.findById(order.getId()).orElseThrow().getStatus());
    }

    /** 旧客户端把空 POST 标成 form-urlencoded：应是 415 可解释错误，而不是 500。 */
    @Test
    void form_encoded_cancel_returns_client_error_instead_of_500() {
        User buyer = register("cancel_form_buyer");
        TradeOrder order = newPendingOrder(buyer, "表单编码取消");
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(jwtUtil.generate(buyer.getId(), buyer.getUsername()));
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);

        ResponseEntity<Map> response = rest.exchange(
                "http://localhost:" + port + "/api/trade/orders/" + order.getId() + "/cancel",
                HttpMethod.POST, new HttpEntity<>("", headers), Map.class);

        assertEquals(HttpStatus.UNSUPPORTED_MEDIA_TYPE, response.getStatusCode());
        assertEquals(41500, ((Number) response.getBody().get("code")).intValue());
        assertEquals(OrderStatus.PENDING, orderRepository.findById(order.getId()).orElseThrow().getStatus());
    }

    private void assertCancelledAndRefunded(User buyer, TradeOrder order, TradeOrder cancelled) {
        assertEquals(OrderStatus.CANCELLED, cancelled.getStatus());
        assertEquals(PostStatus.CLOSED, postRepository.findById(order.getPostId()).orElseThrow().getStatus());
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getBalance()
                .compareTo(new BigDecimal("100.00")));
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getFrozen().compareTo(BigDecimal.ZERO));
    }

    private void assertCancelledAndClosed(TradeOrder order, TradeOrder cancelled) {
        assertEquals(OrderStatus.CANCELLED, cancelled.getStatus());
        assertEquals(PostStatus.CLOSED, postRepository.findById(order.getPostId()).orElseThrow().getStatus());
        assertEquals(0, walletService.getOrCreate(order.getBuyerId()).getFrozen()
                .compareTo(BigDecimal.ZERO));
    }

    private TradeOrder newPendingOrder(User buyer, String title) {
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("取消测试描述");
        request.setPrice(new BigDecimal("40.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        return orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED).orElseThrow();
    }

    private User register(String username) {
        return userService.register(username, "123456", "123456", "取消测试");
    }
}
