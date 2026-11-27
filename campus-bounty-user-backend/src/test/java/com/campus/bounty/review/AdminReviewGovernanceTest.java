package com.campus.bounty.review;

import com.campus.bounty.admin.AdminService;
import com.campus.bounty.common.BizException;
import com.campus.bounty.config.JwtUtil;
import com.campus.bounty.credit.CreditAdminService;
import com.campus.bounty.credit.CreditEvent;
import com.campus.bounty.credit.FulfilService;
import com.campus.bounty.credit.UserCreditRepository;
import com.campus.bounty.credit.dto.CreditGrantReq;
import com.campus.bounty.user.User;
import com.campus.bounty.support.ReviewFlowFixture;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.trade.TradeOrderService;
import com.campus.bounty.trade.TradePostService;
import com.campus.bounty.user.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class AdminReviewGovernanceTest {
    private static final AtomicLong SEQUENCE = new AtomicLong();

    @LocalServerPort
    int port;
    @Autowired
    TestRestTemplate rest;
    @Autowired
    ReviewService reviewService;
    @Autowired
    ReviewAppealService appealService;
    @Autowired
    ReviewAppealRepository appealRepository;
    @Autowired
    ReviewRepository reviewRepository;
    @Autowired
    ReviewStatsService statsService;
    @Autowired
    CreditAdminService creditAdminService;
    @Autowired
    FulfilService fulfilService;
    @Autowired
    UserCreditRepository userCreditRepository;
    @Autowired
    UserService userService;
    @Autowired
    com.campus.bounty.wallet.WalletService walletService;
    @Autowired
    TradePostService postService;
    @Autowired
    TradeOrderService orderService;
    @Autowired
    TradeOrderRepository orderRepository;
    @Autowired
    AdminService adminService;
    @Autowired
    JwtUtil jwtUtil;
    @Autowired
    JdbcTemplate jdbcTemplate;
    private ReviewFlowFixture fixtures;

    @org.junit.jupiter.api.BeforeEach
    void setUpFixtures() {
        fixtures = new com.campus.bounty.support.ReviewFlowFixture(
                userService, walletService, postService, orderService, orderRepository, reviewService);
    }

    @Test
    void risky_reviews_and_pending_appeals_are_separate_queues() {
        User seller = register("gov_seller");
        // 10 分钟内三条 → 第三条进 PENDING 待审队列
        reviewFrom(seller, "这是一条足够长的正常评价内容 A");
        reviewFrom(seller, "这是一条足够长的正常评价内容 B");
        Review burst = reviewFrom(seller, "这是一条足够长的正常评价内容 C");
        Review visible = reviewRepository.findByToUserIdOrderByIdDesc(seller.getId()).stream()
                .filter(item -> item.getStatus() == ReviewStatus.VISIBLE).findFirst().orElseThrow();
        appealService.apply(visible.getId(), seller.getId(), appeal("MALICIOUS", "对方恶意差评"));

        List<Review> pending = reviewRepository.findByStatusOrderByIdDesc(ReviewStatus.PENDING);
        List<ReviewAppeal> appeals = appealRepository
                .findByStatusOrderByIdDesc(ReviewAppeal.STATUS_PENDING,
                        org.springframework.data.domain.PageRequest.of(0, 50)).getContent();

        assertTrue(pending.stream().anyMatch(item -> item.getId().equals(burst.getId())),
                "突增评价应进待审评价队列");
        assertFalse(appeals.isEmpty(), "申诉应在自己的队列里");
    }

    /** 走 HTTP，顺带验证控制器与权限；重算必须同步返回计数且一分钱都不动 */
    @Test
    void manual_recalc_returns_counts_and_does_not_touch_wallet() {
        // 先建管理员再取基线：注册本身就会带出一行信用快照，
        // 基线取晚了就会把「建号」误读成「重算多写了行」
        HttpHeaders admin = adminHeaders();
        User seller = register("recalc_admin_seller");
        reviewFrom(seller, "这是给管理端重算用的正常评价内容");
        BigDecimal before = walletTotal();
        long rowsBefore = userCreditRepository.count();

        ResponseEntity<Map> response = rest.exchange(url("/api/admin/credit/recalc"), HttpMethod.POST,
                new HttpEntity<>(Map.of("userIds", List.of(seller.getId())), admin), Map.class);
        assertEquals(0, ((Number) response.getBody().get("code")).intValue());
        Map<String, Object> data = (Map<String, Object>) response.getBody().get("data");

        assertEquals(1, ((Number) data.get("scanned")).intValue());
        assertEquals(rowsBefore, userCreditRepository.count(), "重算不得增删快照行");
        assertEquals(0, walletTotal().compareTo(before), "S6 全链路不产生任何资金变动");
    }

    @Test
    void granting_training_bonus_caps_at_six_per_month() {
        User user = register("grant_user");
        // 先扣到有余量，否则满分时加分有效增量为 0，测不出上限
        fulfilService.apply(user.getId(), CreditEvent.EVENT_LIABLE, new BigDecimal("-9"),
                "PENALTY", 8_100_001L, "腾出加分空间");

        creditAdminService.grantTrainingBonus(user.getId(), "完成志愿答疑 1 次", admin().getId());
        creditAdminService.grantTrainingBonus(user.getId(), "完成志愿答疑 2 次", admin().getId());
        creditAdminService.grantTrainingBonus(user.getId(), "完成志愿答疑 3 次", admin().getId());

        BizException capped = assertThrows(BizException.class,
                () -> creditAdminService.grantTrainingBonus(user.getId(), "第 4 次授予", admin().getId()));
        assertTrue(capped.getMessage().contains("上限"), capped.getMessage());
        // 12 −9 = 3，授予三次各 +2 → 9；第四次被每月上限拦住
        assertEquals(0, userCreditRepository.findByUserId(user.getId()).orElseThrow().getFulfilPoints()
                .compareTo(new BigDecimal("9.0")));
    }

    @Test
    void granting_is_audited() {
        User user = register("grant_audit");

        creditAdminService.grantTrainingBonus(user.getId(), "完成校园志愿服务", admin().getId());

        Integer audits = jdbcTemplate.queryForObject(
                "select count(*) from t_admin_log where action = 'GRANT_TRAINING_BONUS' and target_id = ?",
                Integer.class, user.getId());
        assertEquals(1, audits);
    }

    @Test
    void grant_request_carries_no_monetary_field() {
        List<String> fields = Arrays.stream(CreditGrantReq.class.getDeclaredFields())
                .map(Field::getName).toList();

        // 能传钱 = 平台对学生有罚款权/发钱权，那是合规红线而不是缺功能
        for (String forbidden : List.of("amount", "money", "reward", "price", "balance")) {
            assertFalse(fields.contains(forbidden), "授予接口不得接受金额字段 " + forbidden);
        }
    }

    @Test
    void stats_counts_are_consistent_with_rows() {
        User seller = register("stats_seller");
        Review first = reviewFrom(seller, "这是统计用例的第一条正常评价内容");
        reviewFrom(seller, "这是统计用例的第二条正常评价内容");
        jdbcTemplate.update("update t_review set status = 'FOLDED', weight = 0.00 where id = ?", first.getId());

        var stats = statsService.stats();

        assertTrue(stats.getFoldedReviews() >= 1);
        assertNotNullNumber(stats.getAverageScore());
        long total = stats.getTierCounts().values().stream().mapToLong(Long::longValue).sum();
        assertEquals(userCreditRepository.count(), total, "档位人数之和必须等于快照行数");
    }

    @Test
    void only_admin_can_reach_the_governance_api() {
        User student = register("gov_student");
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(jwtUtil.generate(student.getId(), student.getUsername()));

        for (String path : List.of("/api/admin/reviews/pending", "/api/admin/reviews/risky",
                "/api/admin/reviews/stats", "/api/admin/credit/users/1/events")) {
            ResponseEntity<Map> response = rest.exchange(url(path), HttpMethod.GET,
                    new HttpEntity<>(headers), Map.class);
            assertEquals(403, response.getStatusCode().value(), path + " 应当拒绝非管理员");
        }
    }

    private void assertNotNullNumber(Double value) {
        assertTrue(value == null || value > 0, "平均星级要么没有样本，要么为正");
    }

    private Review reviewFrom(User seller, String content) {
        return fixtures.reviewAsTrustedBuyer(seller, 5, content);
    }

    private com.campus.bounty.review.dto.ReviewAppealReq appeal(String type, String reason) {
        com.campus.bounty.review.dto.ReviewAppealReq request =
                new com.campus.bounty.review.dto.ReviewAppealReq();
        request.setType(type);
        request.setReason(reason);
        return request;
    }

    private BigDecimal walletTotal() {
        BigDecimal total = jdbcTemplate.queryForObject(
                "select coalesce(sum(balance), 0) from wallet", BigDecimal.class);
        return total == null ? BigDecimal.ZERO : total;
    }

    private User admin() {
        User admin = register("gov_admin");
        jdbcTemplate.update("update t_user set role = 'ADMIN' where id = ?", admin.getId());
        return admin;
    }

    private HttpHeaders adminHeaders() {
        User admin = admin();
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(jwtUtil.generate(admin.getId(), admin.getUsername()));
        return headers;
    }

    private User register(String prefix) {
        return userService.register(prefix + SEQUENCE.incrementAndGet(), "123456", "123456", "治理台用户");
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }
}
