package com.campus.bounty.assistant;

import com.campus.bounty.assistant.dto.AssistantChatReq;
import com.campus.bounty.assistant.dto.AssistantChatResp;
import com.campus.bounty.assistant.dto.AssistantStatusView;
import com.campus.bounty.common.BizException;
import com.campus.bounty.config.JwtUtil;
import com.campus.bounty.dispute.DisputeCaseService;
import com.campus.bounty.trade.RefundClaimService;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 端到端：配额、并发、代操作拦截、隐私隔离、上游失败不扣额度。
 *
 * <p>用假模型替换真实客户端：这些规矩全是助手自己的逻辑，和模型说什么无关；
 * 真调一次 API 只会让测试变慢、变贵、还随机。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "app.assistant.enabled=true",
        "app.assistant.api-key=test-key-for-assistant",
        "app.assistant.daily-quota=3",
        "app.assistant.model=fake-model"
})
@Import(AssistantChatFlowTest.FakeLlmConfig.class)
class AssistantChatFlowTest {
    @LocalServerPort
    int port;
    @Autowired
    TestRestTemplate rest;
    @Autowired
    AssistantService assistantService;
    @Autowired
    AssistantQuotaService quotaService;
    @Autowired
    UserService userService;
    @Autowired
    WalletService walletService;
    @Autowired
    RefundClaimService refundClaimService;
    @Autowired
    DisputeCaseService disputeCaseService;
    @Autowired
    JwtUtil jwtUtil;
    @Autowired
    FakeLlm llm;

    @Test
    void anonymous_status_is_401() {
        ResponseEntity<Map> response = rest.getForEntity(url("/api/assistant/status"), Map.class);
        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
    }

    @Test
    void admin_is_refused() {
        ResponseEntity<Map> login = rest.postForEntity(url("/api/auth/login"),
                Map.of("username", "admin", "password", "admin123"), Map.class);
        String token = ((Map<String, Object>) login.getBody().get("data")).get("token").toString();
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);

        ResponseEntity<Map> response = rest.exchange(url("/api/assistant/status"), HttpMethod.GET,
                new HttpEntity<>(headers), Map.class);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(40300, ((Number) response.getBody().get("code")).intValue());
    }

    @Test
    void status_reports_availability_and_quota() {
        User student = register("assist_status_user");
        AssistantStatusView view = assistantService.status(student.getId());
        assertTrue(view.enabled());
        assertTrue(view.available());
        assertEquals(3, view.dailyLimit());
        assertEquals(3, view.remainingToday());
    }

    @Test
    void wallet_question_returns_a_wallet_card_and_consumes_one_quota() {
        User student = register("assist_wallet_user");
        walletService.recharge(student.getId(), new BigDecimal("66.60"));

        AssistantChatResp response = assistantService.chat(student.getId(),
                new AssistantChatReq("我的钱包余额还有多少", List.of(), "wallet"));

        assertNotNull(response.answer());
        assertNotNull(response.links());
        assertNotNull(response.cards());
        assertNotNull(response.warnings());
        assertTrue(response.cards().stream().anyMatch(card -> "wallet".equals(card.type())));
        assertTrue(llm.lastPrompt().contains("¥66.60"), "Prompt 必须带上本人余额");
        assertEquals(2, response.remainingToday());
    }

    @Test
    void write_request_is_refused_without_consuming_quota_or_calling_model() {
        User student = register("assist_guard_user");
        int callsBefore = llm.calls();

        AssistantChatResp response = assistantService.chat(student.getId(),
                new AssistantChatReq("帮我申请退款", List.of(), "orders"));

        assertTrue(response.answer().contains("不能"));
        assertEquals(callsBefore, llm.calls(), "代操作请求不该发给模型");
        assertEquals(3, response.remainingToday());
        assertTrue(response.cards().isEmpty());
    }

    @Test
    void prompt_never_contains_another_users_money() {
        User rich = register("assist_rich_user");
        walletService.recharge(rich.getId(), new BigDecimal("123.45"));
        User poor = register("assist_poor_user");

        assistantService.chat(rich.getId(), new AssistantChatReq("我的余额是多少", List.of(), "wallet"));
        assertTrue(llm.lastPrompt().contains("¥123.45"));

        assistantService.chat(poor.getId(), new AssistantChatReq("我的余额是多少", List.of(), "wallet"));
        String poorPrompt = llm.lastPrompt();
        assertTrue(poorPrompt.contains("¥0.00"));
        assertFalse(poorPrompt.contains("¥123.45"), "他人金额不得出现在别人的 Prompt 里");
    }

    @Test
    void upstream_timeout_does_not_consume_quota() {
        User student = register("assist_timeout_user");
        llm.failWith(LlmException.timeout("timeout", new RuntimeException("boom")));
        try {
            BizException error = assertThrows(BizException.class, () -> assistantService.chat(student.getId(),
                    new AssistantChatReq("怎么发布悬赏", List.of(), null)));
            assertEquals(50400, error.getCode());
            assertEquals(3, assistantService.status(student.getId()).remainingToday());
        } finally {
            llm.clearFailure();
        }
    }

    @Test
    void quota_runs_out_after_three_answers() {
        User student = register("assist_quota_user");
        quotaService.reset(student.getId());
        for (int i = 0; i < 3; i++) {
            assistantService.chat(student.getId(), new AssistantChatReq("怎么发布悬赏", List.of(), null));
        }
        BizException error = assertThrows(BizException.class, () -> assistantService.chat(student.getId(),
                new AssistantChatReq("怎么发布悬赏", List.of(), null)));
        assertEquals(42900, error.getCode());
    }

    @Test
    void concurrent_question_from_same_user_is_rejected() {
        User student = register("assist_busy_user");
        quotaService.acquire(student.getId());
        try {
            BizException error = assertThrows(BizException.class, () -> assistantService.chat(student.getId(),
                    new AssistantChatReq("怎么发布悬赏", List.of(), null)));
            assertEquals(42901, error.getCode());
        } finally {
            quotaService.release(student.getId());
        }
    }

    @Test
    void empty_question_is_rejected_with_40000() {
        User student = register("assist_blank_user");
        BizException error = assertThrows(BizException.class, () -> assistantService.chat(student.getId(),
                new AssistantChatReq("   ", List.of(), null)));
        assertEquals(40000, error.getCode());
    }

    @Test
    void illegal_page_hint_is_ignored_not_rejected() {
        User student = register("assist_page_user");
        AssistantChatResp response = assistantService.chat(student.getId(),
                new AssistantChatReq("退款怎么申请", List.of(), "../../etc/passwd"));
        assertNotNull(response.answer());
    }

    /**
     * 三个新增的只读查询必须真的能跑。
     *
     * <p>它们只有助手会调，页面路径覆盖不到；一旦 JPQL 写错（例如 order by 里的 case when
     * 在某个方言下不被支持），只有线上第一次提问才会暴露。这里直接把它们点一遍。
     */
    @Test
    void assistant_readonly_queries_execute_and_are_limited() {
        User student = register("assist_query_user");
        walletService.recharge(student.getId(), new BigDecimal("10.00"));

        assertEquals(1, walletService.recentAvailableLogs(student.getId(), 3).size());
        assertTrue(refundClaimService.listMineForAssistant(student.getId(), 3).isEmpty());
        assertTrue(disputeCaseService.listMineForAssistant(student.getId(), 3).isEmpty());
        // limit 无论传什么都夹在 1..20，不会把全表读回来
        assertTrue(walletService.recentAvailableLogs(student.getId(), 0).size() <= 1);
    }

    @Test
    void refund_question_returns_an_empty_state_card_when_there_is_no_claim() {
        User student = register("assist_refund_user");
        AssistantChatResp response = assistantService.chat(student.getId(),
                new AssistantChatReq("我的退款进度到哪了", List.of(), "orders"));

        assertTrue(response.cards().stream().anyMatch(card -> "refund".equals(card.type())),
                "查到了但没有记录时给空状态卡，而不是什么都不给");
        assertTrue(response.cards().stream()
                .flatMap(card -> card.items().stream())
                .anyMatch(item -> item.value().contains("暂无进行中的退款")));
    }

    private User register(String username) {
        return userService.register(username, "123456", "123456", "助手测试");
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }

    @TestConfiguration
    static class FakeLlmConfig {
        @Bean
        @Primary
        FakeLlm fakeLlm() {
            return new FakeLlm();
        }
    }

    /** 记录最后一次 Prompt，方便断言「发出去的到底是什么」 */
    static class FakeLlm implements LlmClient {
        private final AtomicInteger counter = new AtomicInteger();
        private volatile List<LlmMessage> last = List.of();
        private volatile LlmException failure;

        @Override
        public String complete(List<LlmMessage> messages) {
            counter.incrementAndGet();
            this.last = List.copyOf(messages);
            if (failure != null) {
                throw failure;
            }
            return "这是测试回答：按页面提示操作即可。";
        }

        int calls() {
            return counter.get();
        }

        String lastPrompt() {
            return last.isEmpty() ? "" : last.get(0).content();
        }

        void failWith(LlmException exception) {
            this.failure = exception;
        }

        void clearFailure() {
            this.failure = null;
        }
    }
}
