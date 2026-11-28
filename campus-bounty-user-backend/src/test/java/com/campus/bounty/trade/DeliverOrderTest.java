package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;
import com.campus.bounty.config.JwtUtil;
import com.campus.bounty.support.DeliveryFixtures;
import com.campus.bounty.trade.dto.DeliverReq;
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
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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

        DeliverReq blankNote = new DeliverReq("   ", List.of("/uploads/proof-1.png"));
        assertThrows(BizException.class,
                () -> orderService.deliver(order.getId(), seller.getId(), blankNote));

        DeliverReq noAttachment = new DeliverReq("已完成", List.of());
        assertThrows(BizException.class,
                () -> orderService.deliver(order.getId(), seller.getId(), noAttachment));

        assertEquals(OrderStatus.IN_PROGRESS,
                orderRepository.findById(order.getId()).orElseThrow().getStatus());
        assertEquals(0, deliveryRepository.countByOrderId(order.getId()));
    }

    @Test
    void attachments_are_split_into_images_and_files() {
        User buyer = register("deliver_mixed_buyer");
        User seller = register("deliver_mixed_seller");
        TradeOrder order = newInProgressOrder(buyer, seller, "混合附件");
        orderService.deliver(order.getId(), seller.getId(), new DeliverReq("图片与文档都有",
                List.of("/uploads/proof-1.png", "/uploads/report.pdf")));

        Delivery stored = deliveryRepository.findTopByOrderIdOrderByIdDesc(order.getId()).orElseThrow();
        assertEquals("/uploads/proof-1.png", stored.getImages());
        assertEquals("/uploads/report.pdf", stored.getFiles());
    }

    @Test
    void deliver_rejects_more_than_nine_attachments() {
        User buyer = register("deliver_many_buyer");
        User seller = register("deliver_many_seller");
        TradeOrder order = newInProgressOrder(buyer, seller, "附件超限");

        List<String> attachments = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            attachments.add("/uploads/proof-" + i + ".png");
        }

        assertThrows(BizException.class,
                () -> orderService.deliver(order.getId(), seller.getId(), new DeliverReq("超过九个", attachments)));
        assertEquals(OrderStatus.IN_PROGRESS,
                orderRepository.findById(order.getId()).orElseThrow().getStatus());
    }

    @Test
    void deliver_rejects_external_attachment_urls() {
        User buyer = register("deliver_external_buyer");
        User seller = register("deliver_external_seller");
        TradeOrder order = newInProgressOrder(buyer, seller, "外链附件");

        assertThrows(BizException.class,
                () -> orderService.deliver(order.getId(), seller.getId(), new DeliverReq("外链",
                        List.of("https://img.example.com/proof-1.png"))));
        assertEquals(OrderStatus.IN_PROGRESS,
                orderRepository.findById(order.getId()).orElseThrow().getStatus());
    }

    @Test
    void delivery_confirms_directly() {
        User buyer = register("deliver_online_buyer");
        User seller = register("deliver_online_seller");
        TradeOrder order = newInProgressOrder(buyer, seller, "直接确认");
        orderService.deliver(order.getId(), seller.getId(), DeliveryFixtures.online());

        TradeOrder completed = orderService.confirm(order.getId(), buyer.getId());

        assertEquals(OrderStatus.COMPLETED, completed.getStatus());
        assertNotNull(completed.getConfirmedAt());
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
                "note", "已按要求完成，附截图",
                "attachments", List.of("/uploads/proof-1.png"));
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
                new HttpEntity<>(Map.of("note", "已完成"), headers), Map.class);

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
