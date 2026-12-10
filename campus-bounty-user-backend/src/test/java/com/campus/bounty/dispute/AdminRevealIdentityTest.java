package com.campus.bounty.dispute;

import com.campus.bounty.config.JwtUtil;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.trade.TradeOrderService;
import com.campus.bounty.trade.TradePost;
import com.campus.bounty.trade.TradePostService;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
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
import org.springframework.http.HttpMethod;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class AdminRevealIdentityTest {
    @LocalServerPort int port;
    @Autowired TestRestTemplate rest;
    @Autowired UserService userService;
    @Autowired UserRepository userRepository;
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired WalletService walletService;
    @Autowired DisputeCaseService caseService;
    @Autowired JwtUtil jwtUtil;
    @Autowired JdbcTemplate jdbcTemplate;

    @Test
    void reviewer_cannot_reveal_identity() {
        DisputeCase dispute = sampleCase("reveal_rv_buyer", "reveal_rv_seller");
        User reviewer = userRepository.findByUsername("reviewer").orElseThrow();

        ResponseEntity<Map> response = rest.postForEntity(
                url("/api/admin/cases/" + dispute.getId() + "/reveal-identity"),
                new HttpEntity<>(Map.of("reason", "核实双方是否为同一人"), authHeaders(reviewer)), Map.class);

        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        assertEquals(0, auditCount(dispute.getId()));
    }

    @Test
    void admin_reveal_requires_reason() {
        DisputeCase dispute = sampleCase("reveal_blank_buyer", "reveal_blank_seller");
        User admin = admin();

        ResponseEntity<Map> response = rest.postForEntity(
                url("/api/admin/cases/" + dispute.getId() + "/reveal-identity"),
                new HttpEntity<>(Map.of("reason", "  "), authHeaders(admin)), Map.class);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(40000, codeOf(response));
        assertEquals(0, auditCount(dispute.getId()));
    }

    @Test
    @SuppressWarnings("unchecked")
    void admin_reveal_writes_audit_and_returns_order_id() {
        DisputeCase dispute = sampleCase("reveal_ok_buyer", "reveal_ok_seller");
        User admin = admin();

        ResponseEntity<Map> response = rest.postForEntity(
                url("/api/admin/cases/" + dispute.getId() + "/reveal-identity"),
                new HttpEntity<>(Map.of("reason", "核实双方是否为同一人"), authHeaders(admin)), Map.class);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(0, codeOf(response));
        Map<String, Object> data = (Map<String, Object>) response.getBody().get("data");
        assertEquals(dispute.getOrderId().longValue(), ((Number) data.get("orderId")).longValue());

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "select admin_id, action, target_type, target_id, detail from t_admin_log "
                        + "where action = 'REVEAL_IDENTITY' and target_id = ?", dispute.getId());
        assertEquals(1, rows.size());
        Map<String, Object> row = rows.get(0);
        assertEquals(admin.getId().longValue(), ((Number) row.get("admin_id")).longValue());
        assertEquals("CASE", row.get("target_type"));
        assertTrue(((String) row.get("detail")).contains("订单 #" + dispute.getOrderId()));
        assertTrue(((String) row.get("detail")).contains("核实双方是否为同一人"));
    }

    @Test
    void reviewer_can_view_case_detail() {
        DisputeCase dispute = sampleCase("reveal_view_buyer", "reveal_view_seller");
        User reviewer = userRepository.findByUsername("reviewer").orElseThrow();

        ResponseEntity<Map> response = rest.exchange(
                url("/api/admin/cases/" + dispute.getId()), HttpMethod.GET,
                new HttpEntity<>(authHeaders(reviewer)), Map.class);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(0, codeOf(response));
    }

    private DisputeCase sampleCase(String buyerName, String sellerName) {
        User buyer = userService.register(buyerName, "123456", "123456", "揭示身份测试");
        User seller = userService.register(sellerName, "123456", "123456", "揭示身份测试");
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        PublishReq request = new PublishReq();
        request.setTitle("揭示身份测试");
        request.setDescription("揭示身份测试");
        request.setPrice(new BigDecimal("5.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder order = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        order = orderService.accept(order.getId(), seller.getId());
        return caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.NOT_DELIVERED, DamageLevel.TOTAL, "一直没交付"));
    }

    private User admin() {
        return userRepository.findByUsername("admin").orElseThrow();
    }

    private HttpHeaders authHeaders(User user) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(jwtUtil.generate(user.getId(), user.getUsername()));
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    private int auditCount(Long caseId) {
        Integer count = jdbcTemplate.queryForObject(
                "select count(*) from t_admin_log where action = 'REVEAL_IDENTITY' and target_id = ?",
                Integer.class, caseId);
        return count == null ? 0 : count;
    }

    private int codeOf(ResponseEntity<Map> response) {
        return ((Number) response.getBody().get("code")).intValue();
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }
}