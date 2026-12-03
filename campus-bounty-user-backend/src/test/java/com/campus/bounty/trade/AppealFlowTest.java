package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;
import com.campus.bounty.config.JwtUtil;
import com.campus.bounty.notification.NotificationService;
import com.campus.bounty.support.DeliveryFixtures;
import com.campus.bounty.support.ProviderFixtures;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.trade.dto.ServicePublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletAccount;
import com.campus.bounty.wallet.WalletService;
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
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class AppealFlowTest {
    @LocalServerPort int port;
    @Autowired TestRestTemplate rest;
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired AppealService appealService;
    @Autowired AppealRepository appealRepository;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired TradePostRepository postRepository;
    @Autowired WalletService walletService;
    @Autowired NotificationService notificationService;
    @Autowired UserService userService;
    @Autowired UserRepository userRepository;
    @Autowired JwtUtil jwtUtil;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired com.campus.bounty.provider.ServiceProviderRepository providerRepository;
    @Autowired com.campus.bounty.provider.ServiceSlotService slotService;

    @Test
    void open_sets_disputed_and_notifies_other_party() {
        User buyer = register("appeal_buyer_1");
        User seller = register("appeal_seller_1");
        TradeOrder order = inProgress(buyer.getId(), seller.getId());

        Appeal appeal = appealService.open(order.getId(), seller.getId(), "我已取件对方却要取消");

        assertEquals(OrderStatus.DISPUTED, orderRepository.findById(order.getId()).orElseThrow().getStatus());
        assertEquals("IN_PROGRESS", appeal.getFromStatus());
        assertEquals("OPEN", appeal.getStatus());
        assertEquals(seller.getId(), appeal.getAppellantId());
        assertTrue(notificationService.list(buyer.getId()).stream()
                .anyMatch(n -> "APPEAL_CREATED".equals(n.getType())));
    }

    @Test
    void open_rejects_empty_outsider_duplicate_and_pending() {
        User buyer = register("appeal_buyer_2");
        User seller = register("appeal_seller_2");
        User outsider = register("appeal_outsider_2");
        TradeOrder order = inProgress(buyer.getId(), seller.getId());

        assertThrows(BizException.class, () -> appealService.open(order.getId(), buyer.getId(), ""));
        assertThrows(BizException.class, () -> appealService.open(order.getId(), buyer.getId(), "   "));
        assertThrows(BizException.class, () -> appealService.open(order.getId(), buyer.getId(), "x".repeat(501)));
        assertThrows(BizException.class, () -> appealService.open(order.getId(), outsider.getId(), "外人"));

        appealService.open(order.getId(), buyer.getId(), "对方拖延");
        assertThrows(BizException.class, () -> appealService.open(order.getId(), seller.getId(), "重复申诉"));

        User pendingBuyer = register("appeal_pending_buyer_2");
        TradeOrder pending = newPendingOrder(pendingBuyer.getId());
        assertThrows(BizException.class, () -> appealService.open(pending.getId(), pendingBuyer.getId(), "还没人接单"));
    }

    @Test
    void disputed_blocks_normal_flows() {
        User buyer = register("appeal_buyer_3");
        User seller = register("appeal_seller_3");
        TradeOrder order = inProgress(buyer.getId(), seller.getId());

        appealService.open(order.getId(), seller.getId(), "送达争议");
        assertThrows(BizException.class, () -> orderService.deliver(order.getId(), seller.getId(),
                DeliveryFixtures.online()));
        assertThrows(BizException.class, () -> orderService.cancel(order.getId(), buyer.getId()));

        Long appealId = appealRepository.findFirstByOrderIdAndStatusOrderByIdDesc(order.getId(), "OPEN")
                .orElseThrow().getId();
        appealService.withdraw(appealId, seller.getId());
        orderService.deliver(order.getId(), seller.getId(), DeliveryFixtures.online());

        appealService.open(order.getId(), buyer.getId(), "未收到货");
        assertThrows(BizException.class, () -> orderService.confirm(order.getId(), buyer.getId()));
        assertThrows(BizException.class, () -> orderService.accept(order.getId(), seller.getId()));
    }

    @Test
    void withdraw_restores_status_only_appellant_once() {
        User buyer = register("appeal_buyer_4");
        User seller = register("appeal_seller_4");
        TradeOrder order = inProgress(buyer.getId(), seller.getId());

        Appeal appeal = appealService.open(order.getId(), seller.getId(), "催付");
        assertThrows(BizException.class, () -> appealService.withdraw(appeal.getId(), buyer.getId()));

        Appeal withdrawn = appealService.withdraw(appeal.getId(), seller.getId());
        assertEquals("WITHDRAWN", withdrawn.getStatus());
        assertEquals(OrderStatus.IN_PROGRESS, orderRepository.findById(order.getId()).orElseThrow().getStatus());
        assertNotNull(withdrawn.getHandledAt());
        assertTrue(notificationService.list(buyer.getId()).stream()
                .anyMatch(n -> "APPEAL_WITHDRAWN".equals(n.getType())));
        assertThrows(BizException.class, () -> appealService.withdraw(appeal.getId(), seller.getId()));
    }

    @Test
    void http_appeal_and_view_open_work_for_participants_only() {
        User buyer = register("appeal_buyer_5");
        User seller = register("appeal_seller_5");
        User outsider = register("appeal_outsider_5");
        TradeOrder order = inProgress(buyer.getId(), seller.getId());

        ResponseEntity<Map> created = rest.postForEntity(url("/api/trade/orders/" + order.getId() + "/appeal"),
                new HttpEntity<>(Map.of("reason", "已交付对方不确认"), authHeaders(seller)), Map.class);
        assertEquals(HttpStatus.OK, created.getStatusCode());
        assertEquals(0, ((Number) created.getBody().get("code")).intValue());

        ResponseEntity<Map> view = rest.getForEntity(url("/api/trade/orders/" + order.getId() + "/appeal"),
                Map.class);
        // 未带 token 的查询返回 401
        assertEquals(HttpStatus.UNAUTHORIZED, view.getStatusCode());

        ResponseEntity<Map> participantView = rest.exchange(url("/api/trade/orders/" + order.getId() + "/appeal"),
                org.springframework.http.HttpMethod.GET, new HttpEntity<>(authHeaders(buyer)), Map.class);
        assertEquals(0, ((Number) participantView.getBody().get("code")).intValue());
        Map<String, Object> data = (Map<String, Object>) participantView.getBody().get("data");
        assertEquals("OPEN", data.get("status"));
        assertEquals("IN_PROGRESS", data.get("fromStatus"));

        ResponseEntity<Map> outsiderView = rest.exchange(url("/api/trade/orders/" + order.getId() + "/appeal"),
                org.springframework.http.HttpMethod.GET, new HttpEntity<>(authHeaders(outsider)), Map.class);
        assertEquals(40000, ((Number) outsiderView.getBody().get("code")).intValue());
    }

    @Test
    void admin_release_over_http_settles_once_and_both_parties_see_the_decision() {
        User buyer = register("appeal_release_buyer");
        User seller = register("appeal_release_seller");
        User admin = registerAdmin("appeal_release_admin");
        TradeOrder order = inProgress(buyer.getId(), seller.getId());
        Appeal appeal = appealService.open(order.getId(), seller.getId(), "请求结算");
        String endpoint = url("/api/admin/appeals/" + appeal.getId() + "/arbitrate");
        Map<String, String> decision = Map.of("outcome", "RELEASE_TO_SELLER", "comment", "双方确认交付记录");

        var forbidden = rest.postForEntity(endpoint, new HttpEntity<>(decision, authHeaders(buyer)), Map.class);
        assertEquals(HttpStatus.FORBIDDEN, forbidden.getStatusCode());
        var pending = rest.exchange(url("/api/admin/appeals?status=OPEN"),
                HttpMethod.GET, new HttpEntity<>(authHeaders(admin)), Map.class);
        assertEquals(0, code(pending));
        assertTrue(pending.getBody().get("data").toString().contains("请求结算"));

        var released = rest.postForEntity(endpoint, new HttpEntity<>(decision, authHeaders(admin)), Map.class);
        assertEquals(0, code(released));
        assertEquals(OrderStatus.COMPLETED, orderRepository.findById(order.getId()).orElseThrow().getStatus());
        assertEquals(PostStatus.CLOSED, postRepository.findById(order.getPostId()).orElseThrow().getStatus());
        assertMoney("80.00", walletService.getOrCreate(buyer.getId()).getBalance());
        assertMoney("0.00", walletService.getOrCreate(buyer.getId()).getFrozen());
        assertMoney("20.00", walletService.getOrCreate(seller.getId()).getBalance());
        assertEquals(1, auditCount(appeal.getId()));
        assertEquals(1, resolutionNotices(buyer, order));
        assertEquals(1, resolutionNotices(seller, order));

        var repeat = rest.postForEntity(endpoint, new HttpEntity<>(decision, authHeaders(admin)), Map.class);
        assertEquals(40000, code(repeat));
        assertEquals(1, auditCount(appeal.getId()));
        assertEquals(1, resolutionNotices(buyer, order));
        assertEquals(1, resolutionNotices(seller, order));
        assertMoney("20.00", walletService.getOrCreate(seller.getId()).getBalance());

        String participantEndpoint = url("/api/trade/orders/" + order.getId() + "/appeal");
        var buyerView = rest.exchange(participantEndpoint, HttpMethod.GET,
                new HttpEntity<>(authHeaders(buyer)), Map.class);
        var sellerView = rest.exchange(participantEndpoint, HttpMethod.GET,
                new HttpEntity<>(authHeaders(seller)), Map.class);
        assertEquals(0, code(buyerView));
        Map<?, ?> result = (Map<?, ?>) buyerView.getBody().get("data");
        assertEquals(result, sellerView.getBody().get("data"));
        assertEquals("RESOLVED", result.get("status"));
        assertEquals("RELEASE_TO_SELLER", result.get("outcome"));
        assertEquals("双方确认交付记录", result.get("adminComment"));
        assertNotNull(result.get("handledAt"));
    }

    @Test
    void refund_returns_only_disputed_service_order_funds_and_leaves_listing_open() {
        User buyer = register("appeal_refund_buyer");
        User seller = register("appeal_refund_seller");
        User admin = registerAdmin("appeal_refund_admin");
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        ServicePublishReq request = new ServicePublishReq();
        request.setTitle("申诉退款服务");
        request.setDescription("服务帖包含两笔订单");
        request.setCategory("学习");
        request.setPrice(new BigDecimal("20.00"));
        ProviderFixtures.openShop(providerRepository, seller.getId());
        TradePost post = postService.publishService(seller.getId(), request);
        TradeOrder disputed = orderService.buy(post.getId(), buyer.getId(),
                ProviderFixtures.slot(slotService, post.getId(), seller.getId(), 1).id());
        TradeOrder other = orderService.buy(post.getId(), buyer.getId(),
                ProviderFixtures.slot(slotService, post.getId(), seller.getId(), 2).id());
        Appeal appeal = appealService.open(disputed.getId(), buyer.getId(), "未交付");

        assertThrows(BizException.class, () ->
                appealService.arbitrate(appeal.getId(), admin.getId(), AppealOutcome.REFUND_TO_BUYER, "  "));
        Appeal resolved = appealService.arbitrate(appeal.getId(), admin.getId(),
                AppealOutcome.REFUND_TO_BUYER, "订单未履行");
        assertEquals("REFUND_TO_BUYER", resolved.getOutcome());
        assertEquals(OrderStatus.CANCELLED, orderRepository.findById(disputed.getId()).orElseThrow().getStatus());
        assertEquals(OrderStatus.IN_PROGRESS, orderRepository.findById(other.getId()).orElseThrow().getStatus());
        assertEquals(PostStatus.OPEN, postRepository.findById(post.getId()).orElseThrow().getStatus());
        assertMoney("80.00", walletService.getOrCreate(buyer.getId()).getBalance());
        assertMoney("20.00", walletService.getOrCreate(buyer.getId()).getFrozen());
        assertMoney("0.00", walletService.getOrCreate(seller.getId()).getBalance());
        assertEquals(1, walletService.logs(buyer.getId()).stream()
                .filter(log -> "UNFREEZE".equals(log.getType())
                        && disputed.getId().equals(log.getOrderId())
                        && log.getAccount() == WalletAccount.AVAILABLE)
                .count());
    }

    private long resolutionNotices(User user, TradeOrder order) {
        return notificationService.list(user.getId()).stream()
                .filter(n -> "APPEAL_RESOLVED".equals(n.getType()) && order.getId().equals(n.getRefId()))
                .count();
    }

    private long auditCount(Long appealId) {
        return jdbcTemplate.queryForObject("""
                select count(*) from t_admin_log
                where action = 'ARBITRATE_APPEAL' and target_type = 'APPEAL' and target_id = ?
                """, Long.class, appealId);
    }

    private User registerAdmin(String username) {
        User admin = register(username);
        admin.setRole("ADMIN");
        return userRepository.save(admin);
    }

    private int code(ResponseEntity<Map> response) {
        return ((Number) response.getBody().get("code")).intValue();
    }

    private void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual));
    }

    private TradeOrder inProgress(Long buyerId, Long sellerId) {
        TradeOrder order = newPendingOrder(buyerId);
        return orderService.accept(order.getId(), sellerId);
    }

    private TradeOrder newPendingOrder(Long buyerId) {
        walletService.recharge(buyerId, new BigDecimal("100.00"));
        PublishReq request = new PublishReq();
        request.setTitle("申诉测试");
        request.setDescription("申诉流程测试");
        request.setCategory("跑腿");
        request.setPrice(new BigDecimal("20.00"));
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyerId, request);
        return orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED).orElseThrow();
    }

    private User register(String username) {
        return userService.register(username, "123456", "123456", "申诉测试");
    }

    private HttpHeaders authHeaders(User user) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(jwtUtil.generate(user.getId(), user.getUsername()));
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }
}
