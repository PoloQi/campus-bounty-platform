package com.campus.bounty.config;

import com.campus.bounty.message.ChatWebSocketHandler;
import com.campus.bounty.message.NotifyWebSocketHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@EnableWebSocket
@RequiredArgsConstructor
public class WebSocketConfig implements WebSocketConfigurer {
    private final ChatWebSocketHandler chatWebSocketHandler;
    private final NotifyWebSocketHandler notifyWebSocketHandler;
    private final TokenHandshakeInterceptor tokenHandshakeInterceptor;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(chatWebSocketHandler, "/ws/chat")
                .addInterceptors(tokenHandshakeInterceptor)
                .setAllowedOriginPatterns("*");
        // 通知走独立通道：私信是双向会话，通知是单向推送，混在一个 handler 里
        // 会让「客户端发来的消息」这条攻击面扩大到本不该接受的入口
        registry.addHandler(notifyWebSocketHandler, "/ws/notify")
                .addInterceptors(tokenHandshakeInterceptor)
                .setAllowedOriginPatterns("*");
    }
}
