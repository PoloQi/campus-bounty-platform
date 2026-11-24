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
import com.campus.bounty.support.DeliveryFixtures;
import com.campus.bounty.wallet.ReconService;
import com.campus.bounty.wallet.WalletService;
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
    @Autowired PenaltyRepository penaltyRepository;
    @Autowired ReconService reconService;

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
    void overturn_moves_only_the_delta_and_conserves_funds() {
        Scene scene = executedVerdict("改判差额");
        // 原判退 2 / 放 8：买家 92、卖家 8
        BigDecimal buyerBefore = walletService.getOrCreate(scene.buyer.getId()).getBalance();
        BigDecimal sellerBefore = walletService.getOrCreate(scene.seller.getId()).getBalance();
        VerdictAppeal appeal = appealService.apply(scene.verdictId, scene.buyer.getId(), "判轻了", null);

        VerdictAppeal handled = appealService.handle(appeal.getId(), thirdAdmin().getId(),
                new VerdictAppealService.AppealDecision(VerdictAppealResult.OVERTURNED,
                        new BigDecimal("5.00"), new BigDecimal("5.00"),
                        DamageLevel.MAJOR, Liability.SELLER, "QUALITY_MAJOR", "改判退一半"));

        assertEquals(VerdictAppealStatus.OVERTURNED, handled.getStatus());
        assertNotNull(handled.getNewVerdictId());
        // 只搬 3 元差额，不是把整单重结一次
        assertEquals(0, walletService.getOrCreate(scene.buyer.getId()).getBalance()
                .compareTo(buyerBefore.add(new BigDecimal("3.00"))));
        assertEquals(0, walletService.getOrCreate(scene.seller.getId()).getBalance()
                .compareTo(sellerBefore.subtract(new BigDecimal("3.00"))));
        assertEquals("BALANCED", reconService.run(java.time.LocalDate.now()).getStatus());
    }

    @Test
    void old_verdict_is_marked_superseded_after_replacement() {
        Scene scene = executedVerdict("原判作废");
        VerdictAppeal appeal = appealService.apply(scene.verdictId, scene.buyer.getId(), "认定有误", null);

        VerdictAppeal handled = appealService.handle(appeal.getId(), thirdAdmin().getId(),
                new VerdictAppealService.AppealDecision(VerdictAppealResult.OVERTURNED,
                        new BigDecimal("5.00"), new BigDecimal("5.00"),
                        DamageLevel.MAJOR, Liability.SELLER, "QUALITY_MAJOR", "改判"));

        Verdict old = verdictRepository.findById(scene.verdictId).orElseThrow();
        assertEquals(VerdictStatus.SUPERSEDED, old.getStatus(), "改判不是驳回，不能用 REJECTED");
        assertNotNull(old.getExecutedAt(), "被替代的单仍要保留执行时间，历史才可追溯");
        Verdict replacement = verdictRepository.findById(handled.getNewVerdictId()).orElseThrow();
        assertEquals(VerdictStatus.EXECUTED, replacement.getStatus());
        assertEquals(0, replacement.getRefundAmount().compareTo(new BigDecimal("5.00")));
        assertEquals(caseRepository.findById(scene.disputeId).orElseThrow().getVerdictId(),
                replacement.getId(), "案件要指向新裁决单");
    }

    @Test
    void insufficient_balance_records_penalty_for_shortfall() {
        Scene scene = executedVerdict("改判余额不足");
        // 卖家把 8 元挪走，只剩 0，改判要多退 3 元根本扣不出来
        walletService.moveAvailableUpTo(scene.seller.getId(), register("va_sink").getId(),
                new BigDecimal("8.00"), null, "TEST_OUT", "TEST_IN", "腾空余额");
        VerdictAppeal appeal = appealService.apply(scene.verdictId, scene.buyer.getId(), "判轻了", null);

        appealService.handle(appeal.getId(), thirdAdmin().getId(),
                new VerdictAppealService.AppealDecision(VerdictAppealResult.OVERTURNED,
                        new BigDecimal("5.00"), new BigDecimal("5.00"),
                        DamageLevel.MAJOR, Liability.SELLER, "QUALITY_MAJOR", "改判退一半"));

        Penalty debt = penaltyRepository.findAll().stream()
                .filter(item -> Penalty.TYPE_COMPENSATE.equals(item.getType())
                        && scene.seller.getId().equals(item.getUserId()))
                .findFirst().orElseThrow();
        assertEquals(0, debt.getAmount().compareTo(new BigDecimal("3.00")));
        assertEquals("PENDING", debt.getRecoverStatus());
        assertEquals(0, walletService.getOrCreate(scene.seller.getId()).getBalance().signum(),
                "扣不出来就记账，不能把余额扣成负数");
    }

    @Test
    void after_sale_appeal_cannot_overturn() {
        AfterSaleScene scene = afterSaleVerdict("售后不改判");
        VerdictAppeal appeal = appealService.apply(scene.verdictId, scene.buyer.getId(), "还想多退", null);

        BizException error = assertThrows(BizException.class,
                () -> appealService.handle(appeal.getId(), thirdAdmin().getId(),
                        new VerdictAppealService.AppealDecision(VerdictAppealResult.OVERTURNED,
                                new BigDecimal("10.00"), BigDecimal.ZERO,
                                DamageLevel.MAJOR, Liability.SELLER, null, "改判全额退")));
        assertEquals(true, error.getMessage().contains("售后"), "要提示用户重新发起售后，而不是改判");
    }

    private record Scene(Long verdictId, Long disputeId, User buyer, User seller,
                         User creator, User reviewer) {
    }

    private record AfterSaleScene(Long verdictId, User buyer, User seller) {
    }

    /** 售后案件走到裁决执行：COMPLETED → 售后 → 出单 → 复核 → 执行 */
    private AfterSaleScene afterSaleVerdict(String title) {
        User buyer = register("va_as_buyer");
        User seller = register("va_as_seller");
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("售后改判用例");
        request.setPrice(new BigDecimal("10.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder pending = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        TradeOrder accepted = orderService.accept(pending.getId(), seller.getId());
        orderService.deliver(accepted.getId(), seller.getId(), DeliveryFixtures.online());
        orderService.confirm(accepted.getId(), buyer.getId());

        DisputeCase dispute = caseService.open(accepted.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.AFTER_SALE, ReasonCode.QUALITY, DamageLevel.MAJOR, "完成后发现瑕疵"));
        User creator = admin();
        User reviewer = secondAdmin("va_as_reviewer");
        Verdict verdict = verdictService.create(dispute.getId(), VerdictSource.ADMIN,
                new BigDecimal("7.00"), new BigDecimal("3.00"), ReasonCode.QUALITY, "退三成", creator.getId());
        verdictService.review(verdict.getId(), reviewer.getId());
        verdictService.execute(verdict.getId(), reviewer.getId());
        return new AfterSaleScene(verdict.getId(), buyer, seller);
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
