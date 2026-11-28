package com.campus.bounty.credit;

import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class FulfilServiceTest {
    @Autowired
    UserService userService;
    @Autowired
    FulfilService fulfilService;
    @Autowired
    UserCreditRepository userCreditRepository;
    @Autowired
    CreditEventRepository creditEventRepository;

    @Test
    void registering_a_user_creates_a_credit_snapshot_row() {
        User user = userService.register("credit_new_user", "123456", "123456", "信用新用户");

        UserCredit credit = userCreditRepository.findByUserId(user.getId()).orElseThrow();
        // 初值是先验均值 4.00，不是 S4 那个列默认值 5.00：新号不该一出生就满分
        assertEquals(0, credit.getCreditScore().compareTo(new BigDecimal("4.00")));
        assertEquals(0, credit.getFulfilPoints().compareTo(new BigDecimal("12.0")));
        assertEquals(YearMonth.now().toString(), credit.getPointMonth());
        assertEquals(0, credit.getReviewCount());
    }

    @Test
    void ensure_is_idempotent_for_legacy_users() {
        User user = userService.register("credit_legacy_user", "123456", "123456", "存量用户");
        userCreditRepository.deleteById(userCreditRepository.findByUserId(user.getId()).orElseThrow().getId());

        UserCredit first = fulfilService.ensure(user.getId());
        UserCredit second = fulfilService.ensure(user.getId());

        assertEquals(first.getId(), second.getId(), "重复 ensure 不得再建一行");
    }

    @Test
    void ledger_sums_only_the_requested_track() {
        User user = userService.register("credit_ledger_user", "123456", "123456", "账本用户");
        event(user.getId(), CreditEvent.TRACK_FULFIL, CreditEvent.EVENT_LIABLE, "-3");
        event(user.getId(), CreditEvent.TRACK_FULFIL, CreditEvent.EVENT_ON_TIME, "0.5");
        // 口碑分轨是重算出来的、评审事实 delta 恒为 0，都不该混进履约分账本
        event(user.getId(), CreditEvent.TRACK_JURY, CreditEvent.EVENT_JURY, "0");

        assertEquals(0, fulfilService.ledgerSum(user.getId(), CreditEvent.TRACK_FULFIL)
                .compareTo(new BigDecimal("-2.5")));
        assertEquals(0, fulfilService.ledgerSum(user.getId(), CreditEvent.TRACK_JURY)
                .compareTo(BigDecimal.ZERO));
        assertEquals(0, fulfilService.ledgerSum(user.getId(), CreditEvent.TRACK_REPUTE)
                .compareTo(BigDecimal.ZERO), "无行时求和应返回 0 而不是 null");
    }

    @Test
    void new_snapshot_starts_at_the_prior_not_full_marks() {
        UserCredit credit = fulfilService.newSnapshot(9_999_999L);

        assertEquals(0, credit.getCreditScore().compareTo(new BigDecimal("4.00")));
        assertTrue(credit.getFulfilPoints().compareTo(new BigDecimal("12.0")) == 0);
    }

    @Test
    void points_never_go_below_the_floor_and_the_ledger_still_adds_up() {
        User user = register("credit_floor_user");

        // 三次 −9：12 → 3 → −6 → 申请 −9 只生效 −6，被下限夹住
        fulfilService.apply(user.getId(), CreditEvent.EVENT_LIABLE, new BigDecimal("-9"), "PENALTY", 1L, "一次");
        fulfilService.apply(user.getId(), CreditEvent.EVENT_LIABLE, new BigDecimal("-9"), "PENALTY", 2L, "二次");
        fulfilService.apply(user.getId(), CreditEvent.EVENT_LIABLE, new BigDecimal("-9"), "PENALTY", 3L, "三次");

        UserCredit credit = userCreditRepository.findByUserId(user.getId()).orElseThrow();
        assertEquals(0, credit.getFulfilPoints().compareTo(new BigDecimal("-12.0")));
        // 申请总和是 −27，生效只有 −24。流水必须记生效值，
        // 否则 12 + Σ(delta) 对不上当前分，账本就废了
        assertEquals(0, fulfilService.ledgerSum(user.getId(), CreditEvent.TRACK_FULFIL)
                .compareTo(new BigDecimal("-24.0")));
    }

    @Test
    void positive_events_are_capped_at_twelve_and_write_no_event_when_nothing_changed() {
        User user = register("credit_ceiling_user");
        int eventsBefore = count(user.getId());

        fulfilService.apply(user.getId(), CreditEvent.EVENT_ON_TIME, new BigDecimal("0.5"), "ORDER", 1L, "已满");

        UserCredit credit = userCreditRepository.findByUserId(user.getId()).orElseThrow();
        assertEquals(0, credit.getFulfilPoints().compareTo(new BigDecimal("12.0")));
        assertEquals(eventsBefore, count(user.getId()), "满分时的正向事件不该留一行空记录");
    }

    @Test
    void same_penalty_applied_twice_does_not_double_deduct() {
        User user = register("credit_idempotent_user");

        fulfilService.apply(user.getId(), CreditEvent.EVENT_LIABLE, new BigDecimal("-3"), "PENALTY", 77L, "同一张单");
        fulfilService.apply(user.getId(), CreditEvent.EVENT_LIABLE, new BigDecimal("-3"), "PENALTY", 77L, "重放");

        UserCredit credit = userCreditRepository.findByUserId(user.getId()).orElseThrow();
        assertEquals(0, credit.getFulfilPoints().compareTo(new BigDecimal("9.0")));
        assertEquals(1, count(user.getId()));
    }

    @Test
    void reversal_restores_points_and_keeps_the_ledger_reconstructable() {
        User user = register("credit_reverse_user");
        UserCredit deducted = fulfilService.apply(user.getId(), CreditEvent.EVENT_LIABLE,
                new BigDecimal("-6"), "PENALTY", 88L, "判责扣分");

        fulfilService.reverse(user.getId(), deducted.getFulfilPoints().subtract(new BigDecimal("12")), 88L, "改判");

        UserCredit credit = userCreditRepository.findByUserId(user.getId()).orElseThrow();
        assertEquals(0, credit.getFulfilPoints().compareTo(new BigDecimal("12.0")));
        assertEquals(0, fulfilService.ledgerSum(user.getId(), CreditEvent.TRACK_FULFIL)
                .compareTo(BigDecimal.ZERO), "冲正后账本应回到起点，Σ(delta) == 0");
    }

    @Test
    void on_time_completion_adds_half_and_early_adds_point_eight() {
        User seller = register("credit_ontime_seller");
        fulfilService.apply(seller.getId(), CreditEvent.EVENT_LIABLE, new BigDecimal("-6"), "PENALTY", 1L, "先扣");
        LocalDateTime doneAt = LocalDateTime.now().minusHours(1);

        // 期限只比交付晚 1 小时 → 按时但没提前，+0.5
        fulfilService.onOrderCompleted(order(seller, doneAt, doneAt.plusHours(1)));
        assertEquals(0, userCreditRepository.findByUserId(seller.getId()).orElseThrow().getFulfilPoints()
                .compareTo(new BigDecimal("6.5")));

        // 提前超过 2 小时完成 → +0.8
        fulfilService.onOrderCompleted(order(seller, doneAt, doneAt.plusHours(5)));
        assertEquals(0, userCreditRepository.findByUserId(seller.getId()).orElseThrow().getFulfilPoints()
                .compareTo(new BigDecimal("7.3")));
    }

    @Test
    void late_and_unmeasured_orders_earn_no_time_event() {
        User seller = register("credit_late_seller");
        LocalDateTime doneAt = LocalDateTime.now();
        // 超时（期限早于交付时刻）：不加分也不扣分。扣分只能经 S5 判责程序，时钟无权定罪
        fulfilService.onOrderCompleted(order(seller, doneAt, doneAt.minusHours(1)));
        // 没有 due_at：无从判断，不产生事件，也不能反过来当成「已测量」
        fulfilService.onOrderCompleted(order(seller, doneAt, null));

        UserCredit credit = userCreditRepository.findByUserId(seller.getId()).orElseThrow();
        assertEquals(0, credit.getFulfilPoints().compareTo(new BigDecimal("12.0")));
        assertEquals(0, count(seller.getId()));
    }

    private TradeOrder order(User seller, LocalDateTime doneAt, LocalDateTime dueAt) {
        TradeOrder order = new TradeOrder();
        order.setId(System.nanoTime());
        order.setSellerId(seller.getId());
        order.setDueAt(dueAt);
        order.setConfirmedAt(doneAt);
        return order;
    }

    private int count(Long userId) {
        return creditEventRepository.findByUserIdOrderByIdDesc(userId, Pageable.unpaged()).getNumberOfElements();
    }

    /**
     * 并发事件不得丢分。
     *
     * <p>这条用例是「加锁读必须回读」那条纪律的唯一执行者：S5 的 JurorStat 就是因为
     * 资格判定先无锁读了同一行，后续 {@code FOR UPDATE} 拿到旧快照，8 票只落 2~3 票。
     * 履约分走的是完全一样的形状（先查快照判资格，再改分）。
     */
    @Test
    void concurrent_events_do_not_lose_points() throws Exception {
        User user = register("credit_concurrent_user");
        int writers = 8;
        ExecutorService pool = Executors.newFixedThreadPool(writers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int index = 0; index < writers; index++) {
                long ref = 10_000L + index;
                futures.add(pool.submit(() -> {
                    try {
                        start.await();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return null;
                    }
                    fulfilService.apply(user.getId(), CreditEvent.EVENT_LIABLE,
                            new BigDecimal("-1"), "PENALTY", ref, "并发扣分");
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        UserCredit credit = userCreditRepository.findByUserId(user.getId()).orElseThrow();
        assertEquals(0, credit.getFulfilPoints().compareTo(new BigDecimal("4.0")),
                "8 个并发 −1 应落在 4.0，实得 " + credit.getFulfilPoints());
        assertEquals(writers, count(user.getId()));
        assertEquals(0, fulfilService.ledgerSum(user.getId(), CreditEvent.TRACK_FULFIL)
                .compareTo(new BigDecimal("-8.0")));
    }

    @Test
    void jury_facts_are_recorded_per_juror_for_the_same_case() {
        User first = register("jury_fact_a");
        User second = register("jury_fact_b");
        long caseId = 4242L;

        fulfilService.recordJuryFact(first.getId(), caseId, true);
        fulfilService.recordJuryFact(second.getId(), caseId, false);
        // 同人同案重复投（撤回再投、并发重放）才应该被挡
        fulfilService.recordJuryFact(first.getId(), caseId, true);

        assertEquals(1, count(first.getId()));
        assertEquals(1, count(second.getId()), "幂等键漏掉 userId 时，第二名陪审员的事实会被第一条挡掉");
    }

    @Test
    void jury_facts_never_change_fulfil_points() {
        User user = register("jury_fact_points");

        fulfilService.recordJuryFact(user.getId(), 909L, true);

        UserCredit credit = userCreditRepository.findByUserId(user.getId()).orElseThrow();
        assertEquals(0, credit.getFulfilPoints().compareTo(new BigDecimal("12.0")),
                "S4 已经用现金奖励评审，分数再动一次就是双重计价");
        assertEquals(1, count(user.getId()), "零增量也要留事实，否则评审等级无从统计");
        assertEquals(0, creditEventRepository
                .findByUserIdOrderByIdDesc(user.getId(), Pageable.unpaged()).getContent().get(0)
                .getDelta().signum());
    }

    private User register(String username) {
        return userService.register(username, "123456", "123456", "履约分用户");
    }

    private void event(Long userId, String track, String type, String delta) {
        CreditEvent event = new CreditEvent();
        event.setUserId(userId);
        event.setTrack(track);
        event.setEventType(type);
        event.setDelta(new BigDecimal(delta));
        event.setScoreAfter(new BigDecimal("12.0"));
        creditEventRepository.save(event);
    }
}
