package com.campus.bounty.message;

import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.config.CurrentUser;
import com.campus.bounty.message.dto.ConversationView;
import com.campus.bounty.message.dto.SendMessageReq;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/chat")
@RequiredArgsConstructor
public class ChatController {
    private final ChatService chatService;
    private final ChatWebSocketHandler chatWebSocketHandler;

    @GetMapping("/history")
    public ApiResponse<List<Message>> history(@RequestParam Long withUserId) {
        return ApiResponse.ok(chatService.history(CurrentUser.id(), withUserId));
    }

    @GetMapping("/conversations")
    public ApiResponse<List<ConversationView>> recentConversations() {
        return ApiResponse.ok(chatService.recentConversations(CurrentUser.id()));
    }

    /** WebSocket 不可用时的兜底发送通道；保存后仍向双方在线窗口实时推送。 */
    @PostMapping("/messages")
    public ApiResponse<Message> send(@RequestBody SendMessageReq request) {
        Message saved = chatService.save(CurrentUser.id(), request.toId(), request.content());
        chatWebSocketHandler.push(saved);
        return ApiResponse.ok(saved);
    }
}
