package com.campus.bounty.assistant;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「帮我看看退款进度」必须放行，「帮我申请退款」必须拦下。
 * 这两句只差三个字，拦错了要么让用户以为事情办好了，要么让正常提问被拒。
 */
class AssistantIntentGuardTest {
    private final AssistantIntentGuard guard = new AssistantIntentGuard();

    @Test
    void blocks_requests_to_act_on_my_behalf() {
        for (String message : new String[]{
                "帮我申请退款", "帮我确认收货", "帮我发布悬赏", "替我付款",
                "帮我把订单取消", "给我充值 50", "帮我申诉", "帮我举报他",
                "帮忙下单", "能帮我投票吗"}) {
            assertNotNull(guard.blockedAnswer(message), "应拦截：" + message);
        }
    }

    @Test
    void allows_requests_to_look_things_up() {
        for (String message : new String[]{
                "帮我看看退款进度", "帮我查一下余额", "我的退款进度到哪了",
                "退款怎么申请", "怎么取消订单", "帮我解释一下小法庭流程",
                "我能不能申请退款", "帮我看看我的信用分"}) {
            assertNull(guard.blockedAnswer(message), "不该拦截：" + message);
        }
    }

    @Test
    void refusal_text_admits_it_cannot_act() {
        String answer = guard.blockedAnswer("帮我申请退款");
        assertTrue(answer.contains("不能"));
        assertFalse(answer.contains("已为你"));
        assertTrue(guard.isWriteRequest("帮我把订单取消"));
    }
}
