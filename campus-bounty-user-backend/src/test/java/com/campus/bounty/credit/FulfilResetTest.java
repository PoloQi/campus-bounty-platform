package com.campus.bounty.credit;

import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 月度重置。重点不是「回到 12」，而是<b>幂等</b>与<b>可恢复</b>：
 * 调度重跑、服务重启、同月二次触发都必须无副作用，否则一次失误会被反复惩罚或被反复洗白。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class FulfilResetTest {
    @Autowired
    UserService userService;
    @Autowired
    FulfilService fulfilService;
    @Autowired
    UserCreditRepository userCreditRepository;
    @Autowired
    CreditEventRepository creditEventRepository;

    @Test
    void first_of_the_month_resets_to_twelve() {
        User user = register("reset_basic");
        deduct(user, "-7");

        boolean demoted = fulfilService.resetMonth(user.getId(), YearMonth.now().plusMonths(1));

        assertFalse(demoted);
        UserCredit credit = userCreditRepository.findByUserId(user.getId()).orElseThrow();
        assertEquals(0, credit.getFulfilPoints().compareTo(new BigDecimal("12.0")));
        assertEquals(YearMonth.now().plusMonths(1).toString(), credit.getPointMonth());
    }

    @Test
    void reset_is_idempotent_after_service_restart() {
        User user = register("reset_twice");
        deduct(user, "-7");
        YearMonth month = YearMonth.now().plusMonths(1);

        // 返回值是「是否降级」，5 分未低于阈值所以为 false；这里真正要验的是第二次毫无副作用
        assertFalse(fulfilService.resetMonth(user.getId(), month));
        int events = events(user.getId());
        assertFalse(fulfilService.resetMonth(user.getId(), month), "同月重复触发应直接返回");

        assertEquals(events, events(user.getId()), "重复重置不得再写流水");
    }

    @Test
    void history_survives_the_reset() {
        User user = register("reset_history");
        deduct(user, "-4");
        deduct(user, "-3");

        fulfilService.resetMonth(user.getId(), YearMonth.now().plusMonths(1));

        // 只重置分值、不清历史：否则「月初乱来、月底洗白」无从追查
        List<CreditEvent> ledger = creditEventRepository
                .findByUserIdOrderByIdDesc(user.getId(), Pageable.unpaged()).getContent();
        assertTrue(ledger.size() >= 3, "扣分明细必须仍在：" + ledger.size());
        assertTrue(ledger.stream().anyMatch(e -> CreditEvent.EVENT_LIABLE.equals(e.getEventType())));
        assertTrue(ledger.stream().anyMatch(e -> CreditEvent.EVENT_RESET.equals(e.getEventType())));
        // 账本仍可重建：12 + Σ(delta) == 当前分
        assertEquals(0, fulfilService.ledgerSum(user.getId(), CreditEvent.TRACK_FULFIL)
                .compareTo(userCreditRepository.findByUserId(user.getId()).orElseThrow().getFulfilPoints()
                        .subtract(new BigDecimal("12"))));
    }

    @Test
    void two_consecutive_low_months_lower_the_next_baseline_to_nine() {
        User user = register("reset_demote");
        deduct(user, "-10");                                    // 12 → 2，本月低于 3
        fulfilService.resetMonth(user.getId(), YearMonth.now().plusMonths(1));   // 回 12，只算一个月低

        deduct(user, "-10");                                    // 又掉到 2

        boolean demoted = fulfilService.resetMonth(user.getId(), YearMonth.now().plusMonths(2));

        assertTrue(demoted, "连续两个自然月低于阈值应降级");
        UserCredit credit = userCreditRepository.findByUserId(user.getId()).orElseThrow();
        assertEquals(0, credit.getFulfilPoints().compareTo(new BigDecimal("9.0")));
    }

    @Test
    void one_low_month_alone_does_not_punish() {
        User user = register("reset_single_low");
        deduct(user, "-10");

        boolean demoted = fulfilService.resetMonth(user.getId(), YearMonth.now().plusMonths(1));

        assertFalse(demoted, "偶然一个月低不该被追责，否则「可恢复」就是空话");
        assertEquals(0, userCreditRepository.findByUserId(user.getId()).orElseThrow().getFulfilPoints()
                .compareTo(new BigDecimal("12.0")));
    }

    private void deduct(User user, String delta) {
        fulfilService.apply(user.getId(), CreditEvent.EVENT_LIABLE, new BigDecimal(delta),
                "PENALTY", nextRef(), "重置用例扣分");
    }

    private Long nextRef() {
        return System.nanoTime();
    }

    private int events(Long userId) {
        return creditEventRepository.findByUserIdOrderByIdDesc(userId, Pageable.unpaged()).getNumberOfElements();
    }

    private User register(String username) {
        return userService.register(username + "_" + System.nanoTime(), "123456", "123456", "重置用户");
    }
}
