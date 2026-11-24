package com.campus.bounty.dispute;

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
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 加锁顺序与幂等。
 *
 * <p>这一层和 ConcurrencyGuardTest 分开：那边验证「同一动作并发只生效一次」，
 * 这里验证「不同动作并发不会互相踩」，也就是加锁顺序有没有写反。
 *
 * <p>不加 {@code @Transactional}：事务未提交时另一个线程什么都看不到，
 * 锁也就无从验证，用例会变成"看着并发、其实串行"的假绿。代价是数据真实落库，
 * 所以这里独占一个内存库。
 */
@SpringBootTest(properties =
        "spring.datasource.url=jdbc:h2:mem:campus_bounty_idem;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@ActiveProfiles("test")
class ConcurrencyIdempotencyTest {
    @Autowired WalletService walletService;
    @Autowired UserService userService;
    @Autowired UserRepository userRepository;
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired DisputeCaseService caseService;
    @Autowired VerdictService verdictService;
    @Autowired VerdictRepository verdictRepository;
    @Autowired VerdictAppealService appealService;
    @Autowired PenaltyService penaltyService;
    @Autowired PenaltyRepository penaltyRepository;
    @Autowired JdbcClient jdbc;

    @Test
    void concurrent_execute_settles_once() throws Exception {
        Scene scene = executedReadyVerdict("并发执行");

        List<Throwable> errors = race(
                () -> verdictService.execute(scene.verdictId(), scene.reviewer().getId()),
                () -> verdictService.execute(scene.verdictId(), scene.reviewer().getId()));

        assertTrue(errors.isEmpty(), "重复执行应幂等返回，实际异常：" + errors);
        assertEquals(OrderStatus.COMPLETED,
                orderRepository.findById(scene.orderId()).orElseThrow().getStatus());
        assertEquals(1, logCount(scene.buyer().getId(), "REFUND"), "退款只能记一次");
        assertEquals(1, logCount(scene.seller().getId(), "INCOME"), "放款只能记一次");
        assertMoney("95.00", walletService.getOrCreate(scene.buyer().getId()).getBalance());
        assertMoney("5.00", walletService.getOrCreate(scene.seller().getId()).getBalance());
    }

    @Test
    void concurrent_handle_overturn_moves_delta_once() throws Exception {
        Scene scene = executedVerdict("并发改判");
        VerdictAppeal appeal = appealService.apply(scene.verdictId(), scene.buyer().getId(), "判轻了", null);
        User judge = secondAdmin("idem_judge");
        // 原判退 5，改判退 8：只搬 3 元差额
        VerdictAppealService.AppealDecision decision = new VerdictAppealService.AppealDecision(
                VerdictAppealResult.OVERTURNED, new BigDecimal("8.00"), new BigDecimal("2.00"),
                DamageLevel.MAJOR, Liability.SELLER, "QUALITY_MAJOR", "改判退八成");

        List<Throwable> errors = race(
                () -> appealService.handle(appeal.getId(), judge.getId(), decision),
                () -> appealService.handle(appeal.getId(), judge.getId(), decision));

        assertTrue(errors.isEmpty(), "重复受理应返回同一结论，实际异常：" + errors);
        assertEquals(1, logCount(scene.seller().getId(), "ADJUST_OUT"), "差额只能搬一次");
        assertEquals(2, verdictRepository.findByCaseIdOrderByIdDesc(scene.disputeId()).size(),
                "一张被替代 + 一张改判单，不能出现第三张");
        assertMoney("2.00", walletService.getOrCreate(scene.seller().getId()).getBalance());
        assertMoney("98.00", walletService.getOrCreate(scene.buyer().getId()).getBalance());
    }

    @Test
    void concurrent_recover_does_not_double_charge() throws Exception {
        Scene scene = executedVerdict("并发追偿");
        Penalty penalty = penaltyService.recordCompensation(scene.seller().getId(), scene.disputeId(),
                scene.orderId(), scene.verdictId(), new BigDecimal("3.00"), "并发追偿用例");

        List<Throwable> errors = race(
                () -> penaltyService.recover(penalty.getId(), scene.reviewer().getId()),
                () -> penaltyService.recover(penalty.getId(), scene.reviewer().getId()));

        assertTrue(errors.isEmpty(), "重复追偿应幂等返回，实际异常：" + errors);
        assertEquals(1, logCount(scene.seller().getId(), "RECOVER"), "扣款只能记一次");
        // 卖家原有 5 元，追偿 3 元后剩 2 元；再扣一次就会变成 -1
        assertMoney("2.00", walletService.getOrCreate(scene.seller().getId()).getBalance());
        Penalty saved = penaltyRepository.findById(penalty.getId()).orElseThrow();
        assertEquals("DONE", saved.getRecoverStatus());
        assertMoney("3.00", saved.getRecoveredAmount());
    }

    @Test
    void execute_and_withdraw_race_never_leaves_negative_balance() throws Exception {
        Scene scene = executedReadyVerdict("执行与撤回竞争");

        List<Throwable> errors = race(
                () -> verdictService.execute(scene.verdictId(), scene.reviewer().getId()),
                () -> caseService.withdraw(scene.disputeId(), scene.buyer().getId()));

        // 两个动作互斥：一个成功另一个必然失败（订单已结算或案件已撤回），这不算错
        assertTrue(errors.size() <= 1, "最多只应有一方失败，实际：" + errors);
        assertTrue(walletService.getOrCreate(scene.buyer().getId()).getBalance().signum() >= 0);
        assertTrue(walletService.getOrCreate(scene.seller().getId()).getBalance().signum() >= 0);
        assertTrue(walletService.getOrCreate(scene.buyer().getId()).getFrozen().signum() >= 0);
        // 无论谁赢，钱只能落在一种状态：要么已结算，要么仍冻结在托管里
        BigDecimal refunded = walletService.logs(scene.buyer().getId()).stream()
                .filter(log -> "REFUND".equals(log.getType()))
                .map(log -> log.getAmount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertTrue(refunded.compareTo(BigDecimal.ZERO) == 0
                        || refunded.compareTo(new BigDecimal("5.00")) == 0,
                "退款额只能是 0 或 5.00，实际 " + refunded.toPlainString());
    }

    private record Scene(Long orderId, Long disputeId, Long verdictId, User buyer, User seller,
                         User reviewer) {
    }

    /** 出单 + 复核，停在待执行 */
    private Scene executedReadyVerdict(String title) {
        Scene base = openCase(title);
        User creator = admin();
        User reviewer = secondAdmin("idem_reviewer");
        // 用种子规则 QUALITY_MAJOR 的原比例 50%，避免为了造数据去调规则库
        Verdict verdict = verdictService.create(base.disputeId(), VerdictSource.ADMIN,
                new BigDecimal("5.00"), new BigDecimal("5.00"), ReasonCode.QUALITY, "质量问题，退一半",
                creator.getId(),
                new VerdictFacts(Liability.SELLER, DamageLevel.MAJOR, "QUALITY_MAJOR", 1,
                        new BigDecimal("0.50")));
        verdictService.review(verdict.getId(), reviewer.getId());
        return new Scene(base.orderId(), base.disputeId(), verdict.getId(), base.buyer(), base.seller(), reviewer);
    }

    /** 出单 + 复核 + 执行（原判退 25%） */
    private Scene executedVerdict(String title) {
        Scene ready = executedReadyVerdict(title);
        verdictService.execute(ready.verdictId(), ready.reviewer().getId());
        return ready;
    }

    private Scene openCase(String title) {
        User buyer = register("idem_buyer");
        User seller = register("idem_seller");
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("并发幂等用例");
        request.setPrice(new BigDecimal("10.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder pending = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        TradeOrder order = orderService.accept(pending.getId(), seller.getId());
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "质量问题"));
        return new Scene(order.getId(), dispute.getId(), null, buyer, seller, null);
    }

    private List<Throwable> race(Runnable... actions) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(actions.length);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (Runnable action : actions) {
                futures.add(pool.submit(() -> {
                    start.await();
                    action.run();
                    return null;
                }));
            }
            start.countDown();
            List<Throwable> errors = new ArrayList<>();
            for (Future<?> future : futures) {
                try {
                    future.get(30, TimeUnit.SECONDS);
                } catch (ExecutionException error) {
                    errors.add(error.getCause());
                }
            }
            return errors;
        } finally {
            pool.shutdownNow();
        }
    }

    private long logCount(Long userId, String type) {
        return walletService.logs(userId).stream()
                .filter(log -> type.equals(log.getType()))
                .count();
    }

    private void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual),
                "期望 " + expected + "，实际 " + actual);
    }

    private User register(String prefix) {
        return userService.register(prefix + "_" + System.nanoTime(), "123456", "123456", "并发幂等");
    }

    private User admin() {
        return userRepository.findByUsername("admin").orElseThrow();
    }

    private User secondAdmin(String prefix) {
        User user = register(prefix);
        jdbc.sql("update t_user set role = 'ADMIN' where id = :id").param("id", user.getId()).update();
        return user;
    }
}
