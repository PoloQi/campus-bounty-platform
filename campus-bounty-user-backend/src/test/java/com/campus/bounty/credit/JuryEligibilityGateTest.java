package com.campus.bounty.credit;

import com.campus.bounty.dispute.JuryService;
import com.campus.bounty.dispute.dto.JuryEligibilityView;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class JuryEligibilityGateTest {
    @Autowired
    JuryService juryService;
    @Autowired
    UserService userService;
    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void new_user_without_reviews_is_eligible_because_the_prior_is_four_point_zero() {
        // 这条挡住一个很容易踩的上线事故：门槛切到「评价分 ≥ 4.0」之后，
        // 若把 0 条评价的人算成 0 分，全平台会一夜之间没人能评审
        User juror = jurorWithOrders("prior_pass");

        JuryEligibilityView view = juryService.eligibility(juror.getId());

        assertTrue(view.isEligible(), "先验 4.00 恰好过线：" + view.getMessage());
        assertEquals(0, view.getReputeScore().compareTo(new BigDecimal("4.00")));
        assertFalse(view.isShowScore(), "样本量不足仍不展示分数");
    }

    @Test
    void user_with_three_orders_but_repute_below_four_is_not_eligible() {
        User juror = jurorWithOrders("low_repute");
        setCredit(juror.getId(), "3.90", "12.0");

        JuryEligibilityView view = juryService.eligibility(juror.getId());

        assertFalse(view.isEligible());
        assertTrue(view.getMessage().contains("4.0"), "文案要说清卡在哪一条：" + view.getMessage());
    }

    @Test
    void low_fulfil_points_disqualify_even_with_high_repute() {
        User juror = jurorWithOrders("low_fulfil");
        setCredit(juror.getId(), "4.90", "5.9");

        JuryEligibilityView view = juryService.eligibility(juror.getId());

        assertFalse(view.isEligible(), "履约分低于 6 分不得进入评审");
        assertTrue(view.getMessage().contains("履约"), view.getMessage());
    }

    @Test
    void eligibility_view_exposes_both_numbers() {
        User juror = jurorWithOrders("view_numbers");
        setCredit(juror.getId(), "4.60", "8.0");

        JuryEligibilityView view = juryService.eligibility(juror.getId());

        assertNotNull(view.getReputeScore());
        assertNotNull(view.getFulfilPoints());
        assertTrue(view.isEligible());
        assertEquals(0, view.getFulfilPoints().compareTo(new BigDecimal("8.0")));
    }

    @Test
    void verify_status_is_not_part_of_eligibility() {
        // PB-55 已砍：verify_status 列存在但全仓零引用。
        // 有人日后把它加回门槛，这条会先炸，而不是让评审池莫名缩水
        User juror = jurorWithOrders("verify_free");

        // verify_status 只存在于 S4 迁移的库里，H2 按实体建表、压根没有这一列，
        // 所以「未实现」只能用实体没映射它来证明，而不是去 UPDATE 一个不存在的列
        assertFalse(com.campus.bounty.support.MigrationSqlAssert.declaredColumns(User.class)
                .contains("verify_status"), "PB-55 已砍，User 实体不得映射 verify_status");
        assertTrue(juryService.eligibility(juror.getId()).isEligible());
    }

    /** 评审门槛的前置条件是「完成 ≥3 单」，直接造订单行比走完整交易链更聚焦于本用例 */
    private User jurorWithOrders(String name) {
        User juror = userService.register(name + "_" + System.nanoTime(), "123456", "123456", "评审门槛用户");
        for (int index = 0; index < 3; index++) {
            jdbcTemplate.update("""
                    insert into trade_order (post_id, buyer_id, seller_id, amount, status,
                                            cancel_penalty, refunded_amount, created_at, updated_at)
                    values (?, ?, ?, 10.00, 'COMPLETED', 0.00, 0.00, ?, ?)
                    """, 900_000 + index, juror.getId(), juror.getId(),
                    LocalDateTime.now(), LocalDateTime.now());
        }
        return juror;
    }

    private void setCredit(Long userId, String repute, String points) {
        jdbcTemplate.update("update t_user_credit set credit_score = ?, fulfil_points = ? where user_id = ?",
                repute, points, userId);
    }
}
