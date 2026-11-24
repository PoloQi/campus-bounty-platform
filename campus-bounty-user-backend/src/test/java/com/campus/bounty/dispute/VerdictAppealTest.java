package com.campus.bounty.dispute;

import com.campus.bounty.common.BizException;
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
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * S5-07 裁决复核。
 *
 * <p>复核的全部价值在于「换一个人重新看」。所以这里的用例大部分都在验证
 * <b>谁能受理、谁不能受理</b>，而不是改判怎么算钱——身份限制一旦松动，
 * 复核就变成原裁决人再点一次同意。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class VerdictAppealTest {
    @Autowired VerdictAppealService appealService;
    @Autowired VerdictAppealRepository appealRepository;
    @Autowired VerdictService verdictService;
    @Autowired VerdictRepository verdictRepository;
    @Autowired DisputeCaseService caseService;
    @Autowired DisputeCaseRepository caseRepository;
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired WalletService walletService;
    @Autowired UserService userService;
    @Autowired UserRepository userRepository;
    @Autowired JdbcClient jdbc;

    @Test
    void appeal_within_window_creates_pending_record() {
        Scene scene = executedVerdict("复核受理");

        VerdictAppeal appeal = appealService.apply(scene.verdictId, scene.buyer.getId(),
                "卖家还有一半没做完", "附聊天记录");

        assertEquals(VerdictAppealStatus.PENDING, appeal.getStatus());
        assertEquals(scene.disputeId, appeal.getCaseId());
        assertNotNull(appeal.getExpireAt());
        // 窗口以执行时间为准
        assertEquals(0, appeal.getExpireAt().compareTo(
                verdictRepository.findById(scene.verdictId).orElseThrow().getExecutedAt().plusDays(7)));
    }

    @Test
    void appeal_after_seven_days_is_rejected() {
        Scene scene = executedVerdict("复核超期");
        Verdict verdict = verdictRepository.findById(scene.verdictId).orElseThrow();
        verdict.setExecutedAt(LocalDateTime.now().minusDays(8));
        verdictRepository.saveAndFlush(verdict);

        assertThrows(BizException.class, () -> appealService.apply(scene.verdictId, scene.buyer.getId(),
                "过了很久才想复核", null));
    }

    @Test
    void same_party_cannot_appeal_twice_for_one_case() {
        Scene scene = executedVerdict("重复复核");
        appealService.apply(scene.verdictId, scene.buyer.getId(), "第一次申请", null);

        assertThrows(BizException.class, () -> appealService.apply(scene.verdictId, scene.buyer.getId(),
                "同一个人再来一次", null));
        // 另一方可各自行使一次
        assertNotNull(appealService.apply(scene.verdictId, scene.seller.getId(), "卖家也要复核", null)
                .getId());
    }

    @Test
    void outsider_cannot_apply_for_appeal() {
        Scene scene = executedVerdict("外人复核");
        User outsider = register("va_outsider");

        assertThrows(BizException.class, () -> appealService.apply(scene.verdictId, outsider.getId(),
                "与我无关", null));
    }

    @Test
    void unexecuted_verdict_cannot_be_appealed() {
        Scene scene = executedVerdict("未执行复核");
        Verdict verdict = verdictRepository.findById(scene.verdictId).orElseThrow();
        verdict.setStatus(VerdictStatus.APPROVED);
        verdictRepository.saveAndFlush(verdict);

        assertThrows(BizException.class, () -> appealService.apply(scene.verdictId, scene.buyer.getId(),
                "还没执行", null));
    }

    @Test
    void original_verdict_creator_cannot_handle_appeal() {
        Scene scene = executedVerdict("原裁决人回避");
        VerdictAppeal appeal = appealService.apply(scene.verdictId, scene.buyer.getId(), "申请复核", null);

        assertThrows(BizException.class, () -> appealService.handle(appeal.getId(), scene.creator.getId(),
                new VerdictAppealService.AppealDecision(VerdictAppealResult.UPHELD,
                        null, null, null, null, null, "维持")));
    }

    @Test
    void original_reviewer_and_applicant_cannot_handle_appeal() {
        Scene scene = executedVerdict("原复核人回避");
        VerdictAppeal appeal = appealService.apply(scene.verdictId, scene.buyer.getId(), "申请复核", null);

        assertThrows(BizException.class, () -> appealService.handle(appeal.getId(), scene.reviewer.getId(),
                new VerdictAppealService.AppealDecision(VerdictAppealResult.UPHELD,
                        null, null, null, null, null, "维持")));
        assertThrows(BizException.class, () -> appealService.handle(appeal.getId(), scene.buyer.getId(),
                new VerdictAppealService.AppealDecision(VerdictAppealResult.UPHELD,
                        null, null, null, null, null, "维持")));
    }

    @Test
    void upheld_closes_appeal_without_moving_money() {
        Scene scene = executedVerdict("维持原判");
        VerdictAppeal appeal = appealService.apply(scene.verdictId, scene.buyer.getId(), "申请复核", null);
        BigDecimal buyerBefore = walletService.getOrCreate(scene.buyer.getId()).getBalance();
        BigDecimal sellerBefore = walletService.getOrCreate(scene.seller.getId()).getBalance();

        VerdictAppeal handled = appealService.handle(appeal.getId(), thirdAdmin().getId(),
                new VerdictAppealService.AppealDecision(VerdictAppealResult.UPHELD,
                        null, null, null, null, null, "原判事实清楚"));

        assertEquals(VerdictAppealStatus.UPHELD, handled.getStatus());
        assertEquals(VerdictAppealResult.UPHELD, handled.getResult());
        assertNotNull(handled.getHandledAt());
        assertNull(handled.getNewVerdictId());
        assertEquals(0, walletService.getOrCreate(scene.buyer.getId()).getBalance()
                .compareTo(buyerBefore));
        assertEquals(0, walletService.getOrCreate(scene.seller.getId()).getBalance()
                .compareTo(sellerBefore));
    }

    @Test
    void repeated_handle_returns_same_result_without_moving_money_again() {
        Scene scene = executedVerdict("重复受理");
        VerdictAppeal appeal = appealService.apply(scene.verdictId, scene.buyer.getId(), "申请复核", null);
        User reviewer = thirdAdmin();

        appealService.handle(appeal.getId(), reviewer.getId(),
                new VerdictAppealService.AppealDecision(VerdictAppealResult.REJECTED,
                        null, null, null, null, null, "证据不足，不予受理"));
        BigDecimal buyerAfter = walletService.getOrCreate(scene.buyer.getId()).getBalance();
        VerdictAppeal again = appealService.handle(appeal.getId(), reviewer.getId(),
                new VerdictAppealService.AppealDecision(VerdictAppealResult.UPHELD,
                        null, null, null, null, null, "再点一次"));

        assertEquals(VerdictAppealStatus.REJECTED, again.getStatus(), "已终态的申请不能被第二次结论覆盖");
        assertEquals(0, walletService.getOrCreate(scene.buyer.getId()).getBalance()
                .compareTo(buyerAfter));
    }

    @Test
    void executed_verdict_writes_appeal_deadline_on_case() {
        Scene scene = executedVerdict("复核截止");
        DisputeCase dispute = caseRepository.findById(scene.disputeId).orElseThrow();

        assertNotNull(dispute.getAppealDeadline(), "执行后必须写下复核截止，否则前端没有倒计时可显示");
        assertEquals(0, dispute.getAppealDeadline().compareTo(
                verdictRepository.findById(scene.verdictId).orElseThrow().getExecutedAt().plusDays(7)));
    }

    @Test
    @Disabled("改判差额在 Task 9 实现，此处先占位")
    void overturn_moves_only_the_delta_and_conserves_funds() {
        Scene scene = executedVerdict("改判差额");
        VerdictAppeal appeal = appealService.apply(scene.verdictId, scene.buyer.getId(), "判轻了", null);

        VerdictAppeal handled = appealService.handle(appeal.getId(), thirdAdmin().getId(),
                new VerdictAppealService.AppealDecision(VerdictAppealResult.OVERTURNED,
                        new BigDecimal("5.00"), new BigDecimal("5.00"),
                        DamageLevel.MAJOR, Liability.SELLER, "QUALITY_MAJOR", "改判退一半"));

        assertEquals(VerdictAppealStatus.OVERTURNED, handled.getStatus());
        assertNotNull(handled.getNewVerdictId());
    }

    private record Scene(Long verdictId, Long disputeId, User buyer, User seller,
                         User creator, User reviewer) {
    }

    /** 走完整链路到「裁决已执行」：争议 → 出单 → 复核 → 执行 */
    private Scene executedVerdict(String title) {
        User buyer = register("va_buyer");
        User seller = register("va_seller");
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("复核用例");
        request.setPrice(new BigDecimal("10.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder pending = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        TradeOrder order = orderService.accept(pending.getId(), seller.getId());
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "质量问题"));

        User creator = admin();
        User reviewer = secondAdmin("va_reviewer");
        Verdict verdict = verdictService.create(dispute.getId(), VerdictSource.ADMIN,
                new BigDecimal("8.00"), new BigDecimal("2.00"), ReasonCode.QUALITY,
                "退两成", creator.getId());
        verdictService.review(verdict.getId(), reviewer.getId());
        verdictService.execute(verdict.getId(), reviewer.getId());
        return new Scene(verdict.getId(), dispute.getId(), buyer, seller, creator, reviewer);
    }

    private User register(String prefix) {
        return userService.register(prefix + "_" + System.nanoTime(), "123456", "123456", "复核测试");
    }

    private User admin() {
        return userRepository.findByUsername("admin").orElseThrow();
    }

    private User secondAdmin(String prefix) {
        User user = register(prefix);
        jdbc.sql("update t_user set role = 'ADMIN' where id = :id").param("id", user.getId()).update();
        return user;
    }

    private User thirdAdmin() {
        return secondAdmin("va_judge");
    }
}
