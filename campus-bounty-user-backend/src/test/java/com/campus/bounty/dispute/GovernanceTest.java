package com.campus.bounty.dispute;

import com.campus.bounty.common.BizException;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
import com.campus.bounty.dispute.dto.RelationWarning;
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
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
class GovernanceTest {
    @Autowired DisputeCaseService caseService;
    @Autowired VerdictService verdictService;
    @Autowired DisputeCaseRepository caseRepository;
    @Autowired JuryTaskRepository taskRepository;
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired WalletService walletService;
    @Autowired UserService userService;
    @Autowired UserRepository userRepository;
    @Autowired JdbcTemplate jdbcTemplate;

    @Test
    void challenge_is_allowed_once_per_side() {
        User buyer = register("gov_ch_buyer");
        User seller = register("gov_ch_seller");
        TradeOrder order = inProgressOrder(buyer, seller, "否决权");
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "换个裁判"));

        DisputeCase afterBuyer = caseService.challenge(dispute.getId(), buyer.getId());
        assertTrue(afterBuyer.isBuyerChallengeUsed());
        assertFalse(afterBuyer.isSellerChallengeUsed());

        assertThrows(BizException.class, () -> caseService.challenge(dispute.getId(), buyer.getId()));

        // 另一方仍有自己的那一次
        DisputeCase afterSeller = caseService.challenge(dispute.getId(), seller.getId());
        assertTrue(afterSeller.isSellerChallengeUsed());
    }

    @Test
    void outsider_cannot_challenge() {
        User buyer = register("gov_out_buyer");
        User seller = register("gov_out_seller");
        User outsider = register("gov_out_other");
        TradeOrder order = inProgressOrder(buyer, seller, "越权否决");
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "越权测试"));

        assertThrows(BizException.class, () -> caseService.challenge(dispute.getId(), outsider.getId()));
    }

    // 关联预警：与当事人有历史交易的陪审员必须被标出来
    @Test
    void relations_flag_juror_with_trade_history() {
        User buyer = register("gov_rel_buyer");
        User seller = register("gov_rel_seller");
        User related = register("gov_rel_juror");
        TradeOrder order = inProgressOrder(buyer, seller, "关联预警");
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "关联测试"));

        // 让 related 与 buyer 有过一笔成交
        jdbcTemplate.update("""
                insert into trade_order (post_id, buyer_id, seller_id, amount, status, cancel_penalty, refunded_amount, created_at, updated_at)
                values (?, ?, ?, ?, 'COMPLETED', 0.00, 0.00, ?, ?)
                """, -1L, buyer.getId(), related.getId(), new BigDecimal("2.00"),
                LocalDateTime.now(), LocalDateTime.now());
        // 手工挂一条陪审任务，模拟"抽人时没拦住"
        jdbcTemplate.update("""
                insert into t_jury_task (case_id, juror_id, assigned_at, expire_at)
                values (?, ?, ?, ?)
                """, dispute.getId(), related.getId(), LocalDateTime.now(), LocalDateTime.now().plusHours(24));

        RelationWarning warning = caseService.relations(dispute.getId());

        assertFalse(warning.getFlags().isEmpty());
        assertEquals("TRADE_HISTORY", warning.getFlags().get(0).getReason());
        assertTrue(warning.getSummary().contains("关联"));
    }

    @Test
    void relations_are_clean_without_links() {
        User buyer = register("gov_clean_buyer");
        User seller = register("gov_clean_seller");
        TradeOrder order = inProgressOrder(buyer, seller, "无关联");
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "无关联测试"));

        RelationWarning warning = caseService.relations(dispute.getId());

        assertTrue(warning.getFlags().isEmpty());
        assertTrue(warning.getSummary().contains("未发现"));
    }

    @Test
    void verdict_stats_track_rejections() {
        User buyer = register("gov_stats_buyer");
        User seller = register("gov_stats_seller");
        TradeOrder order = inProgressOrder(buyer, seller, "统计口径");
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "统计"));
        User admin = admin();
        User reviewer = secondAdmin("gov_stats_reviewer");

        Verdict rejected = verdictService.create(dispute.getId(), VerdictSource.ADMIN,
                BigDecimal.ZERO, new BigDecimal("5.00"), ReasonCode.QUALITY, "全额退款", admin.getId());
        verdictService.reject(rejected.getId(), reviewer.getId(), "证据不足");

        VerdictService.VerdictStats stats = verdictService.stats();

        assertTrue(stats.total() >= 1);
        assertTrue(stats.rejected() >= 1);
        assertTrue(stats.bySource().containsKey("ADMIN"));
        assertTrue(stats.creators().stream().anyMatch(item ->
                item.userId().equals(admin.getId()) && item.rejected() >= 1));
        assertTrue(stats.reviewers().stream().anyMatch(item ->
                item.userId().equals(reviewer.getId()) && item.handled() >= 1));
    }

    private User secondAdmin(String username) {
        User user = register(username);
        jdbcTemplate.update("update t_user set role = 'ADMIN' where id = ?", user.getId());
        return user;
    }

    private User admin() {
        return userRepository.findByUsername("admin").orElseThrow();
    }

    private TradeOrder inProgressOrder(User buyer, User seller, String title) {
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("治理测试");
        request.setPrice(new BigDecimal("5.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder order = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        return orderService.accept(order.getId(), seller.getId());
    }

    private User register(String username) {
        return userService.register(username, "123456", "123456", "治理测试");
    }
}
