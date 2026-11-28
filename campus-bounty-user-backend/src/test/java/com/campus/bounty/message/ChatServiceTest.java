package com.campus.bounty.message;

import com.campus.bounty.common.BizException;
import com.campus.bounty.message.dto.ConversationView;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.trade.TradePost;
import com.campus.bounty.trade.TradePostRepository;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
class ChatServiceTest {
    @Autowired
    ChatService chatService;
    @Autowired
    UserService userService;
    @Autowired
    TradeOrderRepository tradeOrderRepository;
    @Autowired
    TradePostRepository tradePostRepository;

    @Test
    void history_contains_only_two_users_messages_in_send_order() {
        User first = register("chat_history_first");
        User second = register("chat_history_second");
        User outsider = register("chat_history_outsider");

        chatService.save(first.getId(), second.getId(), "在吗");
        chatService.save(second.getId(), first.getId(), "在的");
        chatService.save(first.getId(), outsider.getId(), "其他人的消息");

        List<Message> history = chatService.history(first.getId(), second.getId());

        assertEquals(2, history.size());
        assertEquals("在吗", history.get(0).getContent());
        assertEquals("在的", history.get(1).getContent());
        assertEquals(second.getId(), history.get(0).getToId());
        assertEquals(first.getId(), history.get(1).getToId());
    }

    @Test
    void recent_conversations_include_offline_incoming_messages_and_use_latest_id_per_peer() {
        User owner = register("chat_list_owner");
        User first = register("chat_list_first");
        User second = register("chat_list_second");
        User unrelated = register("chat_list_unrelated");

        chatService.save(owner.getId(), first.getId(), "第一条");
        Message incoming = chatService.save(second.getId(), owner.getId(), "离线来信");
        Message latest = chatService.save(first.getId(), owner.getId(), "最新回复");
        chatService.save(first.getId(), unrelated.getId(), "其他会话");

        var conversations = chatService.recentConversations(owner.getId());

        assertEquals(List.of(first.getId(), second.getId()),
                conversations.stream().map(ConversationView::peerId).toList());
        assertEquals(List.of(latest.getId(), incoming.getId()),
                conversations.stream().map(ConversationView::lastMessageId).toList());
        assertEquals(List.of("最新回复", "离线来信"),
                conversations.stream().map(ConversationView::lastMessage).toList());
        assertEquals(List.of(first.getId(), second.getId()),
                conversations.stream().map(ConversationView::lastMessageFromId).toList());
        assertEquals(List.of("私信用户", "私信用户"),
                conversations.stream().map(ConversationView::nickname).toList());
    }

    @Test
    void blank_message_is_not_saved() {
        User first = register("chat_blank_first");
        User second = register("chat_blank_second");

        assertThrows(BizException.class, () -> chatService.save(first.getId(), second.getId(), "  "));
        assertEquals(0, chatService.history(first.getId(), second.getId()).size());
    }

    @Test
    void message_to_missing_user_is_not_saved() {
        User sender = register("chat_missing_sender");

        assertThrows(BizException.class, () -> chatService.save(sender.getId(), 99999999L, "你好"));
        assertEquals(0, chatService.history(sender.getId(), 99999999L).size());
    }

    @Test
    void message_over_database_limit_is_rejected() {
        User sender = register("chat_long_sender");
        User receiver = register("chat_long_receiver");

        assertThrows(BizException.class,
                () -> chatService.save(sender.getId(), receiver.getId(), "x".repeat(1001)));
        assertEquals(0, chatService.history(sender.getId(), receiver.getId()).size());
    }

    @Test
    void stranger_can_only_send_one_message_before_reply() {
        User first = register("chat_rule_stranger_first");
        User second = register("chat_rule_stranger_second");

        chatService.save(first.getId(), second.getId(), "你好");
        BizException error = assertThrows(BizException.class,
                () -> chatService.save(first.getId(), second.getId(), "再问一句"));

        assertTrue(error.getMessage().contains("只能发送一条私信"));
        assertEquals(1, chatService.history(first.getId(), second.getId()).size());
    }

    @Test
    void peer_reply_unblocks_further_messages() {
        User first = register("chat_rule_reply_first");
        User second = register("chat_rule_reply_second");

        chatService.save(first.getId(), second.getId(), "你好");
        chatService.save(second.getId(), first.getId(), "在的");
        chatService.save(first.getId(), second.getId(), "谢谢");

        assertEquals(3, chatService.history(first.getId(), second.getId()).size());
    }

    @Test
    void trade_order_relation_allows_repeated_messages() {
        User buyer = register("chat_rule_order_buyer");
        User seller = register("chat_rule_order_seller");
        TradeOrder order = new TradeOrder();
        order.setPostId(1L);
        order.setBuyerId(buyer.getId());
        order.setSellerId(seller.getId());
        order.setAmount(BigDecimal.ONE);
        tradeOrderRepository.saveAndFlush(order);

        chatService.save(buyer.getId(), seller.getId(), "买家第一条");
        chatService.save(buyer.getId(), seller.getId(), "买家第二条");
        chatService.save(seller.getId(), buyer.getId(), "卖家第一条");
        chatService.save(seller.getId(), buyer.getId(), "卖家第二条");

        assertEquals(4, chatService.history(buyer.getId(), seller.getId()).size());
    }

    @Test
    void invite_relation_allows_repeated_messages() {
        User publisher = register("chat_rule_invite_publisher");
        User invitee = register("chat_rule_invite_invitee");
        TradePost post = new TradePost();
        post.setPublisherId(publisher.getId());
        post.setTitle("定向悬赏");
        post.setDescription("只邀请你");
        post.setPrice(BigDecimal.TEN);
        post.setCategory("跑腿");
        post.setInvitedSellerId(invitee.getId());
        tradePostRepository.saveAndFlush(post);

        chatService.save(publisher.getId(), invitee.getId(), "发布者第一条");
        chatService.save(publisher.getId(), invitee.getId(), "发布者第二条");
        chatService.save(invitee.getId(), publisher.getId(), "受邀人第一条");
        chatService.save(invitee.getId(), publisher.getId(), "受邀人第二条");

        assertEquals(4, chatService.history(publisher.getId(), invitee.getId()).size());
    }

    private User register(String username) {
        return userService.register(username, "123456", "123456", "私信用户");
    }
}
