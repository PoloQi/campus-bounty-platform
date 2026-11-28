package com.campus.bounty.message;

import com.campus.bounty.notification.NotificationPushed;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 站内通知的实时推送通道 {@code /ws/notify}。
 *
 * <p>它是<b>加速通道，不是唯一来源</b>：断线时前端会回落到进页拉取列表，
 * 通知本身永远先落库。做成「只有 WebSocket 可达才可见」的话，一次网络抖动就会让红点永久失真。
 *
 * <p>只推送不落库、不鉴权之外的任何逻辑——写路径仍在 {@code NotificationService}。
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class NotifyWebSocketHandler extends TextWebSocketHandler {
    private final ObjectMapper objectMapper;
    private final ChatService chatService;
    private final Map<Long, Set<WebSocketSession>> online = new ConcurrentHashMap<>();

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws IOException {
        Long userId = userId(session);
        if (userId == null) {
            // 不依赖握手拦截器一定塞了 userId：这个类自己被复用时不该假设别人的契约
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        online.compute(userId, (id, sessions) -> {
            if (sessions == null) {
                sessions = ConcurrentHashMap.newKeySet();
            }
            sessions.add(session);
            return sessions;
        });
        // 建连与握手校验之间存在时间差，期间可能已被封禁
        if (!chatService.isActive(userId)) {
            disconnect(userId);
        }
    }

    /** 客户端只发心跳，不接受任何业务指令：推送是单向的，避免这个通道变成第二个写入口 */
    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws IOException {
        if (!"ping".equals(message.getPayload())) {
            session.close(CloseStatus.POLICY_VIOLATION);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onNotification(NotificationPushed event) {
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("kind", "notification");
        frame.put("id", event.notificationId());
        frame.put("type", event.type());
        frame.put("content", event.content());
        frame.put("refId", event.refId());
        frame.put("createdAt", event.createdAt() == null ? null : event.createdAt().toString());
        deliver(event.userId(), frame);
    }

    private void deliver(Long userId, Map<String, Object> frame) {
        Set<WebSocketSession> sessions = online.get(userId);
        if (sessions == null || sessions.isEmpty()) {
            return;
        }
        for (WebSocketSession session : sessions) {
            send(session, frame);
        }
    }

    private void send(WebSocketSession session, Map<String, Object> frame) {
        synchronized (session) {
            if (!session.isOpen()) {
                return;
            }
            try {
                session.sendMessage(new TextMessage(objectMapper.writeValueAsString(frame)));
            } catch (IOException | IllegalStateException e) {
                log.debug("Could not push notification to session {}", session.getId(), e);
            }
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        online.computeIfPresent(userId(session), (id, sessions) -> {
            sessions.remove(session);
            return sessions.isEmpty() ? null : sessions;
        });
    }

    @TransactionalEventListener
    public void onUserBanned(UserBanned event) {
        disconnect(event.userId());
    }

    private void disconnect(Long userId) {
        Set<WebSocketSession> sessions = online.remove(userId);
        if (sessions == null) {
            return;
        }
        for (WebSocketSession session : sessions) {
            synchronized (session) {
                try {
                    session.close(CloseStatus.POLICY_VIOLATION);
                } catch (IOException | IllegalStateException e) {
                    log.debug("Could not close notify session {}", session.getId(), e);
                }
            }
        }
    }

    private Long userId(WebSocketSession session) {
        Object value = session.getAttributes().get("userId");
        return value instanceof Long id ? id : null;
    }
}
