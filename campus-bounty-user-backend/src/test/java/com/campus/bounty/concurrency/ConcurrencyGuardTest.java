package com.campus.bounty.concurrency;

import com.campus.bounty.dispute.CaseType;
import com.campus.bounty.dispute.DamageLevel;
import com.campus.bounty.dispute.DisputeCase;
import com.campus.bounty.dispute.DisputeCaseService;
import com.campus.bounty.dispute.JurorStat;
import com.campus.bounty.dispute.JurorStatRepository;
import com.campus.bounty.dispute.JuryService;
import com.campus.bounty.dispute.JuryTask;
import com.campus.bounty.dispute.JuryTaskRepository;
import com.campus.bounty.dispute.PartyRole;
import com.campus.bounty.dispute.ReasonCode;
import com.campus.bounty.dispute.VerdictRepository;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
import com.campus.bounty.support.DeliveryFixtures;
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
import com.campus.bounty.wallet.PaymentOrder;
import com.campus.bounty.wallet.PaymentService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 并发守卫，对应计划文档「10.2 测试分层 / 并发测试」一层。
 *
 * <p>这里刻意不加 {@code @Transactional}：事务未提交时另一个线程读不到数据，锁也就无从验证，
 * 用例会变成"看起来并发、实际串行"的假绿。代价是数据真实落库。
 *
 * <p>落库数据用<b>独立内存库</b>隔离（见 {@code spring.datasource.url}）。
 * 不能靠 {@code @DirtiesContext} 重建上下文来清理：H2 的 {@code DB_CLOSE_DELAY=-1}
 * 让内存库跨上下文存活，而 {@code ddl-auto=create-drop} 在某个上下文关闭时会 drop 掉
 * 整库的表，其他仍在缓存中的上下文随即"表不存在"。换成本类独占一个库，
 * 关闭时只会 drop 自己那一个，互不影响。
 *
 * <p>断言口径统一放在"最终状态"而不是"哪个线程报错"：并发下谁先拿锁是会变的，
 * 但"钱只动一次、票只记一张"必须恒定。
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:campus_bounty_race;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@ActiveProfiles("test")
class ConcurrencyGuardTest {
    @Autowired PaymentService paymentService;
    @Autowired WalletService walletService;
    @Autowired UserService userService;
    @Autowired UserRepository userRepository;
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired DisputeCaseService caseService;
    @Autowired JuryService juryService;
    @Autowired JuryTaskRepository taskRepository;
    @Autowired JurorStatRepository statRepository;
    @Autowired VerdictRepository verdictRepository;
    @Autowired JdbcTemplate jdbcTemplate;

    /** 同一支付单被两个回调线程同时投递，余额只能加一次。 */
    @Test
    void concurrent_callbacks_credit_balance_only_once() throws Exception {
        User user = register("race_callback_user");
        PaymentOrder order = paymentService.createRecharge(user.getId(), money("50.00"), "key-race-callback");

        List<Throwable> errors = race(
                () -> paymentService.callback(order.getOrderNo(), "TXN-RACE-CALLBACK", money("50.00")),
                () -> paymentService.callback(order.getOrderNo(), "TXN-RACE-CALLBACK", money("50.00")));

        assertTrue(errors.isEmpty(), "重复回调应正常返回同一张单，实际异常：" + errors);
        assertMoney("50.00", walletService.getOrCreate(user.getId()).getBalance());
        assertEquals(1, logCount(user.getId(), "RECHARGE"));
    }

    /** 买家和"手滑的第二次点击"同时确认，卖家只应收到一次钱。 */
    @Test
    void concurrent_confirms_settle_order_only_once() throws Exception {
        User buyer = register("race_confirm_buyer");
        User seller = register("race_confirm_seller");
        TradeOrder order = deliveredOrder(buyer, seller, "并发确认", money("10.00"));

        List<Throwable> errors = race(
                () -> orderService.confirm(order.getId(), buyer.getId()),
                () -> orderService.confirm(order.getId(), buyer.getId()));

        assertEquals(1, errors.size(), "两个确认请求只应有一个成功，实际异常：" + errors);
        assertEquals(OrderStatus.COMPLETED,
                orderRepository.findById(order.getId()).orElseThrow().getStatus());
        assertMoney("90.00", walletService.getOrCreate(buyer.getId()).getBalance());
        assertEquals(0, walletService.getOrCreate(buyer.getId()).getFrozen().signum());
        assertMoney("10.00", walletService.getOrCreate(seller.getId()).getBalance());
        assertEquals(1, logCount(seller.getId(), "INCOME"));
    }

    /** 同一陪审员并发提交两个不同立场，只会有一票生效，表现分也只加一次。 */
    @Test
    void concurrent_votes_on_same_task_record_one_vote() throws Exception {
        User buyer = register("race_vote_buyer");
        User seller = register("race_vote_seller");
        User juror = createJuror("race_vote_juror");
        TradeOrder order = inProgressOrder(buyer, seller, "并发投票");
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "并发投票用例"));
        juryService.openVoting(dispute.getId());

        List<Throwable> errors = race(
                () -> juryService.vote(dispute.getId(), juror.getId(), PartyRole.BUYER, "并发投买方"),
                () -> juryService.vote(dispute.getId(), juror.getId(), PartyRole.SELLER, "并发投卖方"));

        assertEquals(1, errors.size(), "同一陪审员并发投两票，只应有一票生效，实际异常：" + errors);
        List<JuryTask> tasks = taskRepository.findByCaseIdOrderByIdAsc(dispute.getId());
        assertEquals(1, tasks.size());
        JuryTask stored = tasks.get(0);
        assertTrue(stored.hasVoted());
        assertNotNull(stored.getVote());
        JurorStat stat = statRepository.findByUserId(juror.getId()).orElseThrow();
        assertEquals(1, stat.getVotedCount());
        assertEquals(1, logCount(juror.getId(), "JURY_REWARD"));
    }

    @Test
    void concurrent_fifth_votes_never_create_sixth_seat_or_second_verdict() throws Exception {
        User buyer = register("race_fifth_buyer");
        User seller = register("race_fifth_seller");
        List<User> jurors = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            jurors.add(createJuror("race_fifth_juror_" + i));
        }
        DisputeCase dispute = caseService.open(inProgressOrder(buyer, seller, "第五席竞争").getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "第五席并发"));
        juryService.openVoting(dispute.getId());
        for (int i = 0; i < 4; i++) {
            juryService.vote(dispute.getId(), jurors.get(i).getId(),
                    i % 2 == 0 ? PartyRole.BUYER : PartyRole.SELLER, "前四票 " + i);
        }

        List<Throwable> errors = race(
                () -> juryService.vote(dispute.getId(), jurors.get(4).getId(), PartyRole.BUYER, "第五席 A"),
                () -> juryService.vote(dispute.getId(), jurors.get(5).getId(), PartyRole.SELLER, "第五席 B"));

        assertEquals(1, errors.size(), "关键第五票只应有一个成功：" + errors);
        assertEquals(5, taskRepository.countByCaseId(dispute.getId()));
        assertEquals(1, verdictRepository.findByCaseIdOrderByIdDesc(dispute.getId()).size());
    }

    @Test
    void concurrent_rewards_across_cases_respect_daily_cap() throws Exception {
        User buyer = register("race_reward_buyer");
        User seller = register("race_reward_seller");
        User juror = createJuror("race_reward_juror");
        List<DisputeCase> disputes = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            DisputeCase dispute = caseService.open(inProgressOrder(buyer, seller, "并发奖励 " + i).getId(), buyer.getId(),
                    new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "并发奖励"));
            juryService.openVoting(dispute.getId());
            disputes.add(dispute);
        }

        List<Throwable> errors = race(
                () -> juryService.vote(disputes.get(0).getId(), juror.getId(), PartyRole.BUYER, "并发奖励 0"),
                () -> juryService.vote(disputes.get(1).getId(), juror.getId(), PartyRole.BUYER, "并发奖励 1"),
                () -> juryService.vote(disputes.get(2).getId(), juror.getId(), PartyRole.BUYER, "并发奖励 2"),
                () -> juryService.vote(disputes.get(3).getId(), juror.getId(), PartyRole.BUYER, "并发奖励 3"),
                () -> juryService.vote(disputes.get(4).getId(), juror.getId(), PartyRole.BUYER, "并发奖励 4"));

        assertTrue(errors.isEmpty(), "达到奖励上限不应阻止投票：" + errors);
        assertMoney("2.00", walletService.getOrCreate(juror.getId()).getBalance());
        assertEquals(4, logCount(juror.getId(), "JURY_REWARD"));
        assertEquals(5, statRepository.findByUserId(juror.getId()).orElseThrow().getVotedCount());
        assertEquals(1, taskRepository.findByJurorIdOrderByIdDesc(juror.getId()).stream()
                .filter(task -> "DAILY_CAPPED".equals(task.getRewardStatus())).count());
    }

    /** 让所有任务在同一栅栏后同时起跑，返回各自抛出的异常。 */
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
                } catch (ExecutionException e) {
                    errors.add(e.getCause());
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

    private User createJuror(String username) {
        User juror = register(username);
        LocalDateTime now = LocalDateTime.now();
        for (int i = 0; i < 3; i++) {
            jdbcTemplate.update("""
                    insert into trade_order (post_id, buyer_id, seller_id, amount, status, cancel_penalty, refunded_amount, created_at, updated_at)
                    values (?, ?, ?, ?, 'COMPLETED', 0.00, 0.00, ?, ?)
                    """, -901L, juror.getId(), admin().getId(), money("1.00"), now, now);
        }
        return juror;
    }

    private TradeOrder inProgressOrder(User buyer, User seller, String title) {
        walletService.recharge(buyer.getId(), money("100.00"));
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("并发守卫用例");
        request.setPrice(money("5.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder order = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        return orderService.accept(order.getId(), seller.getId());
    }

    private TradeOrder deliveredOrder(User buyer, User seller, String title, BigDecimal price) {
        walletService.recharge(buyer.getId(), money("100.00"));
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("并发守卫用例");
        request.setPrice(price);
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder order = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        TradeOrder accepted = orderService.accept(order.getId(), seller.getId());
        return orderService.deliver(accepted.getId(), seller.getId(), DeliveryFixtures.online());
    }

    private User admin() {
        return userRepository.findByUsername("admin").orElseThrow();
    }

    private User register(String username) {
        return userService.register(username, "123456", "123456", "并发测试");
    }

    private BigDecimal money(String value) {
        return new BigDecimal(value);
    }

    private void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual),
                "期望 " + expected + "，实际 " + actual);
    }
}
