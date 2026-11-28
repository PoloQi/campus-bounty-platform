package com.campus.bounty.message;

import com.campus.bounty.common.BizException;
import com.campus.bounty.message.dto.ConversationView;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.trade.TradePostRepository;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ChatService {
    private final MessageRepository messageRepository;
    private final UserRepository userRepository;
    private final TradeOrderRepository tradeOrderRepository;
    private final TradePostRepository tradePostRepository;

    @Transactional
    public Message save(Long fromId, Long toId, String content) {
        if (!isActive(fromId)) {
            throw new BizException(40301, "账号不可用");
        }
        if (content == null || content.isBlank()) {
            throw new BizException("消息不能为空");
        }
        if (content.length() > 1000) {
            throw new BizException("消息内容不能超过1000字");
        }
        if (toId == null || !userRepository.existsById(toId)) {
            throw new BizException("接收用户不存在");
        }
        if (!maySend(fromId, toId)) {
            throw new BizException("在对方回复或你们产生交易关联前，只能发送一条私信");
        }
        Message message = new Message();
        message.setFromId(fromId);
        message.setToId(toId);
        message.setContent(content);
        return messageRepository.save(message);
    }

    public List<Message> history(Long meId, Long otherId) {
        return messageRepository.conversation(meId, otherId);
    }

    public List<ConversationView> recentConversations(Long userId) {
        List<MessageRepository.ConversationSummary> summaries = messageRepository.recentConversations(userId);
        if (summaries.isEmpty()) {
            return List.of();
        }
        List<Long> messageIds = summaries.stream()
                .map(MessageRepository.ConversationSummary::getLastMessageId)
                .distinct()
                .toList();
        List<Long> peerIds = summaries.stream()
                .map(MessageRepository.ConversationSummary::getPeerId)
                .distinct()
                .toList();
        Map<Long, Message> messages = messageRepository.findAllById(messageIds).stream()
                .collect(Collectors.toMap(Message::getId, message -> message));
        Map<Long, User> peers = userRepository.findAllById(peerIds).stream()
                .collect(Collectors.toMap(User::getId, user -> user));
        return summaries.stream().map(summary -> {
            Message last = messages.get(summary.getLastMessageId());
            if (last == null) {
                return null;
            }
            User peer = peers.get(summary.getPeerId());
            return new ConversationView(
                    summary.getPeerId(),
                    displayName(summary.getPeerId(), peer),
                    peer == null ? null : peer.getAvatar(),
                    last.getId(),
                    preview(last.getContent()),
                    last.getCreatedAt(),
                    last.getFromId());
        }).filter(Objects::nonNull).toList();
    }

    /** 第一条永远放行；对方回复过或双方有交易/定向邀请关联时不再限制。 */
    private boolean maySend(Long fromId, Long toId) {
        if (!messageRepository.existsByFromIdAndToId(fromId, toId)) {
            return true;
        }
        if (messageRepository.existsByFromIdAndToId(toId, fromId)) {
            return true;
        }
        return tradeOrderRepository.countBetweenBuyerAndSeller(fromId, toId) > 0
                || tradePostRepository.countBetweenPublisherAndInvitee(fromId, toId) > 0;
    }

    private String displayName(Long userId, User user) {
        return user == null || user.getNickname() == null || user.getNickname().isBlank()
                ? "同学 #" + userId : user.getNickname();
    }

    private String preview(String content) {
        String text = content.strip().replaceAll("\\s+", " ");
        int limit = 50;
        if (text.codePointCount(0, text.length()) <= limit) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, limit)) + "…";
    }

    boolean isActive(Long userId) {
        return userRepository.findActiveRole(userId).isPresent();
    }
}
