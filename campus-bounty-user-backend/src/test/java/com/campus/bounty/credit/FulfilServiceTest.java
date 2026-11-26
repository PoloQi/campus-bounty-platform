package com.campus.bounty.credit;

import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.YearMonth;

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
