package com.campus.bounty.assistant;

import com.campus.bounty.assistant.dto.AssistantChatReq;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 意图规划是纯函数，所以这一组测试不需要 Spring：跑得快，也不会因为别人改了数据库就变红。
 */
class AssistantContextPlannerTest {
    private final AssistantProperties properties = new AssistantProperties();
    private final AssistantContextPlanner planner = new AssistantContextPlanner(properties);

    @Test
    void asks_about_my_refund_prefetches_refund_module() {
        var plan = planner.plan("我的退款进度", null, List.of());
        assertEquals(List.of(AssistantContextModule.REFUND_DISPUTE), plan.modules());
    }

    @Test
    void rule_question_about_refund_does_not_touch_personal_data() {
        // 「多久有答复」是流程问题，去翻人家的退款单既没必要也多花查询
        assertTrue(planner.plan("退款申请提交后多久有答复", null, List.of()).isEmpty());
        assertTrue(planner.plan("退款怎么申请", null, List.of()).isEmpty());
    }

    @Test
    void arrival_question_reads_wallet() {
        var plan = planner.plan("退款到账了吗", null, List.of());
        assertTrue(plan.modules().contains(AssistantContextModule.WALLET));
    }

    @Test
    void rule_question_about_withdraw_is_suppressed() {
        assertTrue(planner.plan("余额怎么提现", null, List.of()).isEmpty());
    }

    @Test
    void credit_question_picks_credit_part_only() {
        var plan = planner.plan("我的信用分", null, List.of());
        assertEquals(List.of(AssistantContextModule.CREDIT_PROVIDER), plan.modules());
        assertEquals(List.of(CreditProviderPart.CREDIT), plan.creditParts());
    }

    @Test
    void shop_question_picks_provider_part_only() {
        var plan = planner.plan("我能开店吗", null, List.of());
        assertEquals(List.of(AssistantContextModule.CREDIT_PROVIDER), plan.modules());
        assertEquals(List.of(CreditProviderPart.PROVIDER), plan.creditParts());
    }

    @Test
    void rule_question_about_shop_condition_is_suppressed() {
        assertTrue(planner.plan("开店需要什么条件", null, List.of()).isEmpty());
    }

    @Test
    void follow_up_reuses_previous_turn_module() {
        var history = List.of(new AssistantChatReq.History("user", "我的信用分"),
                new AssistantChatReq.History("assistant", "你的口碑分 4.8。"));
        var plan = planner.plan("那还差多少", "credit", history);
        assertEquals(List.of(AssistantContextModule.CREDIT_PROVIDER), plan.modules());
    }

    @Test
    void page_fallback_covers_short_question_on_wallet_page() {
        var plan = planner.plan("余额呢", "wallet", List.of());
        assertEquals(List.of(AssistantContextModule.WALLET), plan.modules());
    }

    @Test
    void at_most_two_modules_and_the_rest_is_marked_dropped() {
        var plan = planner.plan("我的余额、信用分和退款进度", "orders", List.of());
        assertEquals(2, plan.modules().size());
        assertEquals(1, plan.dropped().size());
        assertFalse(plan.dropped().contains(plan.modules().get(0)));
    }

    @Test
    void illegal_page_is_ignored() {
        var plan = planner.plan("余额呢", "../../etc/passwd", List.of());
        // 页面提示非法时只剩关键词这一条路径；「余额呢」本身是弱线索 + 无规则线索，仍可预取
        assertEquals(List.of(AssistantContextModule.WALLET), plan.modules());
    }

    @Test
    void context_disabled_turns_planner_into_noop() {
        AssistantProperties off = new AssistantProperties();
        off.setContextEnabled(false);
        var plan = new AssistantContextPlanner(off).plan("我的退款进度", "orders", List.of());
        assertTrue(plan.modules().isEmpty());
        assertTrue(plan.creditParts().isEmpty());
    }

    @Test
    void blank_message_plans_nothing() {
        assertTrue(planner.plan("   ", "wallet", List.of()).isEmpty());
        assertTrue(planner.plan(null, null, List.of()).isEmpty());
    }
}
