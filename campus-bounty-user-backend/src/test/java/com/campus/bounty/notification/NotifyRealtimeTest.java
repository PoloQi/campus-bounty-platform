package com.campus.bounty.notification;

import com.campus.bounty.admin.AdminService;
import com.campus.bounty.config.JwtUtil;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class NotifyRealtimeTest {
    private static final AtomicLong SEQUENCE = new AtomicLong();

    @LocalServerPort
    int port;
    @Autowired
    TestRestTemplate rest;
    @Autowired
    NotificationService notificationService;
    @Autowired
    UserService userService;
    @Autowired
    JwtUtil jwtUtil;
    @Autowired
    AdminService adminService;
    @Autowired
    PlatformTransactionManager transactionManager;
    @Autowired
    org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Test
    void online_user_receives_the_frame_without_refreshing() {
        User user = register("notify_online");
        MessageListener listener = new MessageListener();
        WebSocket socket = connect(jwtUtil.generate(user.getId(), user.getUsername()), listener);

        notificationService.push(user.getId(), "ORDER_ACCEPTED", "你的悬赏已被接单", 1234L);

        String frame = take(listener);
        assertTrue(frame.contains("\"kind\":\"notification\""), frame);
        assertTrue(frame.contains("ORDER_ACCEPTED"), frame);
        assertTrue(frame.contains("你的悬赏已被接单"), frame);
        socket.abort();
    }

    /**
     * 回滚的事务不得推送。
     *
     * <p>推送出去却对应一条被回滚的通知，用户点开会发现「通知不存在」——
     * 这比不推送更糟，因为用户以为系统丢了他的消息。
     */
    @Test
    void rolled_back_transaction_does_not_push() {
        User user = register("notify_rollback");
        MessageListener listener = new MessageListener();
        WebSocket socket = connect(jwtUtil.generate(user.getId(), user.getUsername()), listener);
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);

        assertThrows(IllegalStateException.class, () -> transaction.execute(status -> {
            notificationService.push(user.getId(), "EPHEMERAL", "这条会被回滚", 9999L);
            throw new IllegalStateException("boom");
        }));

        assertNullWithin(listener);
        List<Map<String, Object>> list = notifications(user);
        assertTrue(list.stream().noneMatch(item -> "EPHEMERAL".equals(item.get("type"))));
        socket.abort();
    }

    @Test
    void socket_rejects_missing_or_invalid_token() {
        assertThrows(CompletionException.class, () ->
                HttpClient.newHttpClient().newWebSocketBuilder()
                        .buildAsync(URI.create(wsUrl("/ws/notify")), new MessageListener()).join());
        assertThrows(CompletionException.class, () ->
                HttpClient.newHttpClient().newWebSocketBuilder()
                        .buildAsync(URI.create(wsUrl("/ws/notify?token=not-a-jwt")), new MessageListener()).join());
    }

    @Test
    void banning_a_user_closes_the_notify_socket() {
        User user = register("notify_banned");
        MessageListener listener = new MessageListener();
        WebSocket socket = connect(jwtUtil.generate(user.getId(), user.getUsername()), listener);

        adminService.banUser(admin().getId(), user.getId());

        Integer status = closeWithin(listener);
        assertNotNullNumber(status);
        assertFalse(listener.messages.isEmpty() && status == null);
        socket.abort();
    }

    /** 实时只是加速通道：不建连接时，列表接口仍是完整可信的来源 */
    @Test
    void offline_user_still_reads_the_notification_from_the_list_api() {
        User user = register("notify_offline");

        notificationService.push(user.getId(), "DISPUTE_ESCALATED", "案件已转管理员处理", 55L);

        List<Map<String, Object>> list = notifications(user);
        assertTrue(list.stream().anyMatch(item -> "DISPUTE_ESCALATED".equals(item.get("type"))));
    }

    @Test
    void business_instructions_over_the_socket_are_refused() {
        // 通知通道是单向推送。若接受客户端指令，它就变成第二个写入口
        User user = register("notify_writer");
        MessageListener listener = new MessageListener();
        WebSocket socket = connect(jwtUtil.generate(user.getId(), user.getUsername()), listener);

        // 必须发完整帧：sendText(..., false) 是分片开头，服务端会等后续，
        // handleTextMessage 根本不会被触发，那样测的是分片缓冲而不是策略拒绝
        socket.sendText("{\"kind\":\"notification\",\"type\":\"HACK\"", true).join();
        Integer status = closeWithin(listener);

        assertNotNullNumber(status);
        assertEquals(1008, status.intValue(), "非心跳帧应按 POLICY_VIOLATION 关闭");
    }

    private void assertNotNullNumber(Integer value) {
        assertTrue(value != null, "应收到关闭帧");
    }

    private void assertNullWithin(MessageListener listener) {
        String frame = poll(listener, 1500);
        assertTrue(frame == null, "回滚的事务不应推送，实际收到：" + frame);
    }

    private List<Map<String, Object>> notifications(User user) {
        ResponseEntity<Map> response = rest.exchange(url("/api/notify"), HttpMethod.GET,
                new HttpEntity<>(authHeaders(user)), Map.class);
        return (List<Map<String, Object>>) response.getBody().get("data");
    }

    private HttpHeaders authHeaders(User user) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(jwtUtil.generate(user.getId(), user.getUsername()));
        return headers;
    }

    private WebSocket connect(String token, WebSocket.Listener listener) {
        return HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI.create(wsUrl("/ws/notify?token=" + token)), listener).join();
    }

    private String take(MessageListener listener) {
        String frame = poll(listener, 5000);
        assertTrue(frame != null, "未收到推送帧");
        return frame;
    }

    private String poll(MessageListener listener, long millis) {
        try {
            return listener.messages.poll(millis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private Integer closeWithin(MessageListener listener) {
        try {
            return listener.closeStatus.get(5, TimeUnit.SECONDS);
        } catch (Exception timeout) {
            return null;
        }
    }

    private User admin() {
        User admin = register("notify_admin");
        jdbcTemplate.update("update t_user set role = 'ADMIN' where id = ?", admin.getId());
        return admin;
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }

    /** WebSocket 只能用 ws/wss 方案，沿用 ChatWebSocketTest 的转换 */
    private String wsUrl(String path) {
        return "ws://localhost:" + port + path;
    }

    private User register(String prefix) {
        return userService.register(prefix + SEQUENCE.incrementAndGet(), "123456", "123456", "通知用户");
    }

    private static class MessageListener implements WebSocket.Listener {
        private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        private final CompletableFuture<Integer> closeStatus = new CompletableFuture<>();
        private final StringBuilder text = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            text.append(data);
            if (last) {
                messages.add(text.toString());
                text.setLength(0);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closeStatus.complete(statusCode);
            return null;
        }

        // 不加 @Override：JDK 把它声明为 default 方法，此工具链下覆盖注解反而报「不覆盖超类方法」
        public void onError(WebSocket webSocket, java.io.IOException error) {
            closeStatus.complete(-1);
        }
    }
}
