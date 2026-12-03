package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;
import com.campus.bounty.config.JwtUtil;
import com.campus.bounty.credit.CreditProperties;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.trade.dto.PostView;
import com.campus.bounty.trade.dto.ServicePublishReq;
import com.campus.bounty.trade.dto.UpdatePostReq;
import com.campus.bounty.user.User;
import com.campus.bounty.support.ProviderFixtures;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.Wallet;
import com.campus.bounty.wallet.WalletAccount;
import com.campus.bounty.wallet.WalletLog;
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
class UpdateBountyTest {
    @LocalServerPort int port;
    @Autowired TestRestTemplate rest;
    @Autowired TradePostService postService;
    @Autowired TradePostRepository postRepository;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired TradeOrderService orderService;
    @Autowired WalletService walletService;
    @Autowired UserService userService;
    @Autowired JwtUtil jwtUtil;
    @Autowired CreditProperties creditProperties;
    @Autowired com.campus.bounty.provider.ServiceProviderRepository providerRepository;

    @Test
    void raising_the_bounty_updates_fields_order_and_freezes_the_difference() {
        User publisher = register("update_bounty_raise");
        walletService.recharge(publisher.getId(), new BigDecimal("100.00"));
        TradePost post = postService.publish(publisher.getId(), publishRequest("20.00"));
        TradeOrder order = orderRepository.findByPostId(post.getId()).orElseThrow();
        UpdatePostReq request = updateRequest("35.00", "帮忙搬书");

        PostView view = postService.update(post.getId(), publisher.getId(), request);

        assertEquals("帮忙搬书", view.getPost().getTitle());
        assertEquals("新的需求描述", view.getPost().getDescription());
        assertEquals("/uploads/new.png", view.getPost().getImages());
        assertEquals("图书馆门口", view.getPost().getAddress());
        assertEquals("学习辅导", view.getPost().getCategory());
        assertMoney("35.00", view.getPost().getPrice());
        assertEquals(request.getDeadline(), view.getPost().getDeadline());
        assertMoney("35.00", view.getOrder().getAmount());
        assertEquals(request.getDeadline().plusHours(creditProperties.getBountyDueHours()),
                view.getOrder().getDueAt());

        Wallet wallet = walletService.getOrCreate(publisher.getId());
        assertMoney("65.00", wallet.getBalance());
        assertMoney("35.00", wallet.getFrozen());

        WalletLog topUp = walletService.logs(publisher.getId()).stream()
                .filter(log -> "FREEZE".equals(log.getType()) && log.getAccount() == WalletAccount.AVAILABLE)
                .filter(log -> log.getOrderId().equals(order.getId()))
                .findFirst()
                .orElseThrow();
        assertMoney("-15.00", topUp.getAmount());
        assertTrue(topUp.getRemark().contains("补冻"));
    }

    @Test
    void lowering_the_bounty_refunds_the_difference_with_a_clear_remark() {
        User publisher = register("update_bounty_lower");
        walletService.recharge(publisher.getId(), new BigDecimal("100.00"));
        TradePost post = postService.publish(publisher.getId(), publishRequest("20.00"));
        TradeOrder order = orderRepository.findByPostId(post.getId()).orElseThrow();

        postService.update(post.getId(), publisher.getId(), updateRequest("12.00", "降低赏金"));

        Wallet wallet = walletService.getOrCreate(publisher.getId());
        assertMoney("88.00", wallet.getBalance());
        assertMoney("12.00", wallet.getFrozen());
        assertMoney("12.00", orderRepository.findById(order.getId()).orElseThrow().getAmount());

        WalletLog refund = walletService.logs(publisher.getId()).stream()
                .filter(log -> "UNFREEZE".equals(log.getType()) && log.getAccount() == WalletAccount.AVAILABLE)
                .findFirst()
                .orElseThrow();
        assertMoney("8.00", refund.getAmount());
        assertTrue(refund.getRemark().contains("退回差额"));
    }

    @Test
    void insufficient_balance_for_a_raise_rolls_back_everything() {
        User publisher = register("update_bounty_no_funds");
        walletService.recharge(publisher.getId(), new BigDecimal("20.00"));
        TradePost post = postService.publish(publisher.getId(), publishRequest("20.00"));
        TradeOrder order = orderRepository.findByPostId(post.getId()).orElseThrow();

        assertThrows(BizException.class, () ->
                postService.update(post.getId(), publisher.getId(), updateRequest("35.00", "涨到 35")));

        TradePost reloaded = postRepository.findById(post.getId()).orElseThrow();
        assertEquals("帮取快递", reloaded.getTitle());
        assertMoney("20.00", reloaded.getPrice());
        assertMoney("20.00", orderRepository.findById(order.getId()).orElseThrow().getAmount());
        Wallet wallet = walletService.getOrCreate(publisher.getId());
        assertMoney("0", wallet.getBalance());
        assertMoney("20.00", wallet.getFrozen());
    }

    @Test
    void only_the_publisher_can_update_and_accepted_bounties_are_locked() {
        User publisher = register("update_bounty_owner");
        User outsider = register("update_bounty_outsider");
        User accepter = register("update_bounty_accepter");
        walletService.recharge(publisher.getId(), new BigDecimal("50.00"));
        TradePost post = postService.publish(publisher.getId(), publishRequest("20.00"));
        TradeOrder order = orderRepository.findByPostId(post.getId()).orElseThrow();

        assertThrows(BizException.class, () ->
                postService.update(post.getId(), outsider.getId(), updateRequest("25.00", "别人改")));

        orderService.accept(order.getId(), accepter.getId());
        assertThrows(BizException.class, () ->
                postService.update(post.getId(), publisher.getId(), updateRequest("25.00", "接单后改")));

        TradePost reloaded = postRepository.findById(post.getId()).orElseThrow();
        assertEquals("帮取快递", reloaded.getTitle());
        assertMoney("20.00", reloaded.getPrice());
        assertMoney("20.00", orderRepository.findById(order.getId()).orElseThrow().getAmount());
    }

    @Test
    void expired_bounty_can_be_reopened_by_editing_the_deadline() {
        User publisher = register("update_bounty_expired");
        walletService.recharge(publisher.getId(), new BigDecimal("40.00"));
        TradePost post = postService.publish(publisher.getId(), publishRequest("20.00"));
        post.setDeadline(BountyDeadline.now().minusMinutes(1));
        postRepository.save(post);

        UpdatePostReq tooLate = updateRequest("20.00", "仍未复活");
        tooLate.setDeadline(BountyDeadline.now().minusMinutes(1));
        assertThrows(BizException.class, () -> postService.update(post.getId(), publisher.getId(), tooLate));

        UpdatePostReq revived = updateRequest("25.00", "重新开放");
        PostView view = postService.update(post.getId(), publisher.getId(), revived);

        assertEquals(revived.getDeadline(), view.getPost().getDeadline());
        assertMoney("25.00", view.getOrder().getAmount());
    }

    @Test
    void junk_category_is_rejected_before_adjusting_escrow() {
        User publisher = register("update_bounty_junk_category");
        walletService.recharge(publisher.getId(), new BigDecimal("30.00"));
        TradePost post = postService.publish(publisher.getId(), publishRequest("20.00"));
        UpdatePostReq request = updateRequest("25.00", "改个分类");
        request.setCategory("1231312312");

        assertThrows(BizException.class, () ->
                postService.update(post.getId(), publisher.getId(), request));

        assertMoney("20.00", postRepository.findById(post.getId()).orElseThrow().getPrice());
        assertMoney("20.00", orderRepository.findByPostId(post.getId()).orElseThrow().getAmount());
        Wallet wallet = walletService.getOrCreate(publisher.getId());
        assertMoney("10.00", wallet.getBalance());
        assertMoney("20.00", wallet.getFrozen());
    }

    @Test
    void cancelled_bounty_cannot_be_edited() {
        User publisher = register("update_bounty_cancelled");
        walletService.recharge(publisher.getId(), new BigDecimal("30.00"));
        TradePost post = postService.publish(publisher.getId(), publishRequest("20.00"));
        TradeOrder order = orderRepository.findByPostId(post.getId()).orElseThrow();
        orderService.cancel(order.getId(), publisher.getId());

        assertThrows(BizException.class, () ->
                postService.update(post.getId(), publisher.getId(), updateRequest("25.00", "取消后改")));
        assertEquals("帮取快递", postRepository.findById(post.getId()).orElseThrow().getTitle());
    }

    @Test
    void service_post_can_be_updated_over_http_without_touching_the_wallet() {
        User publisher = register("update_service_http");
        ServicePublishReq publish = new ServicePublishReq();
        publish.setTitle("高数答疑");
        publish.setDescription("线上一对一答疑");
        publish.setPrice(new BigDecimal("30.00"));
        publish.setCategory("学习辅导");
        // S8 之后发布服务要求 APPROVED 服务者
        ProviderFixtures.openShop(providerRepository, publisher.getId());
        TradePost post = postService.publishService(publisher.getId(), publish);

        UpdatePostReq request = updateRequest("45.00", "高数答疑（提价）");
        request.setDeadline(null);
        request.setAddress(null);
        ResponseEntity<Map> response = rest.exchange(url("/api/trade/posts/" + post.getId()),
                HttpMethod.PUT, new HttpEntity<>(request, authHeaders(publisher)), Map.class);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(0, code(response));
        Map data = (Map) response.getBody().get("data");
        Map updated = (Map) data.get("post");
        assertEquals("高数答疑（提价）", updated.get("title"));
        assertMoney("45.00", new BigDecimal(updated.get("price").toString()));
        assertNull(data.get("order"));

        assertTrue(orderRepository.findByPostId(post.getId()).isEmpty());
        Wallet wallet = walletService.getOrCreate(publisher.getId());
        assertMoney("0", wallet.getBalance());
        assertMoney("0", wallet.getFrozen());
    }

    @Test
    void http_update_requires_login() {
        User publisher = register("update_bounty_unauth");
        walletService.recharge(publisher.getId(), new BigDecimal("30.00"));
        TradePost post = postService.publish(publisher.getId(), publishRequest("20.00"));

        ResponseEntity<Map> response = rest.exchange(url("/api/trade/posts/" + post.getId()),
                HttpMethod.PUT, new HttpEntity<>(updateRequest("25.00", "未登录")), Map.class);

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertEquals(40100, code(response));
        assertNotNull(postRepository.findById(post.getId()).orElse(null));
    }

    private PublishReq publishRequest(String price) {
        PublishReq request = new PublishReq();
        request.setTitle("帮取快递");
        request.setDescription("菜鸟驿站取件后送到宿舍");
        request.setPrice(new BigDecimal(price));
        request.setCategory("跑腿");
        request.setAddress("东区3号宿舍楼下");
        request.setImages("[\"parcel.jpg\"]");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        return request;
    }

    private UpdatePostReq updateRequest(String price, String title) {
        UpdatePostReq request = new UpdatePostReq();
        request.setTitle(title);
        request.setDescription("新的需求描述");
        request.setImages("/uploads/new.png");
        request.setPrice(new BigDecimal(price));
        request.setCategory("学习辅导");
        request.setAddress("图书馆门口");
        request.setDeadline(LocalDateTime.now().plusDays(2));
        return request;
    }

    private User register(String username) {
        return userService.register(username, "123456", "123456", "悬赏修改测试");
    }

    private HttpHeaders authHeaders(User user) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(jwtUtil.generate(user.getId(), user.getUsername()));
        return headers;
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }

    private int code(ResponseEntity<Map> response) {
        return ((Number) response.getBody().get("code")).intValue();
    }

    private void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual));
    }
}