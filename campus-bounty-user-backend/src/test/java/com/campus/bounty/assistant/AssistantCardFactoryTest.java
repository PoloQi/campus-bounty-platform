package com.campus.bounty.assistant;

import com.campus.bounty.assistant.AssistantContextSnapshot.Block;
import com.campus.bounty.assistant.AssistantContextSnapshot.Credit;
import com.campus.bounty.assistant.AssistantContextSnapshot.Dispute;
import com.campus.bounty.assistant.AssistantContextSnapshot.Entry;
import com.campus.bounty.assistant.AssistantContextSnapshot.Gap;
import com.campus.bounty.assistant.AssistantContextSnapshot.Provider;
import com.campus.bounty.assistant.AssistantContextSnapshot.Refund;
import com.campus.bounty.assistant.AssistantContextSnapshot.Wallet;
import com.campus.bounty.assistant.dto.AssistantCard;
import com.campus.bounty.assistant.dto.AssistantCardItem;
import com.campus.bounty.credit.FulfilTier;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 卡片的三个验收点：数量封顶、长度封顶、失败不当成空。
 */
class AssistantCardFactoryTest {
    private final AssistantCardFactory factory = new AssistantCardFactory();

    @Test
    void wallet_card_shows_balance_and_at_most_three_logs() {
        Wallet wallet = new Wallet(new BigDecimal("120.50"), new BigDecimal("5.00"), List.of(
                log("INCOME", "20.00", "120.50"),
                log("FREEZE", "-5.00", "115.50"),
                log("RECHARGE", "100.00", "120.50")));
        AssistantCard card = only(snapshot(wallet, null, null, Block.unloaded(), Block.unloaded()));
        assertEquals("wallet", card.type());
        assertEquals("¥120.50", card.items().get(0).value());
        assertTrue(card.items().get(0).emphasis());
        assertTrue(card.items().size() <= 6);
        assertEquals("wallet", card.actions().get(0).page());
        assertTrue(card.actions().get(0).args().isEmpty());
    }

    @Test
    void credit_card_hides_raw_score_below_sample_threshold() {
        Credit credit = new Credit(false, new BigDecimal("3.20"), 1, new BigDecimal("8.5"),
                FulfilTier.GOOD, 2, 2, 2, FulfilTier.EXCELLENT, new BigDecimal("10.0"));
        AssistantCard card = only(snapshot(null, credit, null, Block.unloaded(), Block.unloaded()));
        assertEquals("credit", card.type());
        String repute = card.items().get(0).value();
        assertTrue(repute.contains("暂无评分"));
        assertFalse(repute.contains("3.20"));
        // 达人门槛：完成 2/2、评价 1/2 → 还差 1 条评价
        assertTrue(card.items().stream().anyMatch(item -> item.value().contains("再有 1 条评价")));
        // 8.5 分距 EXCELLENT 的 10 分还差 1.5
        assertTrue(card.items().stream()
                .anyMatch(item -> item.label().equals("升级空间") && item.value().contains("1.5")));
    }

    @Test
    void provider_card_lists_unmet_gaps_and_review_comment() {
        Provider provider = new Provider("REJECTED", "数理小课堂", "封面缺失",
                false, List.of(new Gap("履约分", "5.0 分", "6.0 分")), false, 0, 0);
        AssistantCard card = only(snapshot(null, null, provider, Block.unloaded(), Block.unloaded()));
        assertEquals("provider", card.type());
        assertEquals("danger", card.tone());
        assertTrue(card.items().stream().anyMatch(item -> item.label().equals("审核意见")));
        assertTrue(card.items().stream().anyMatch(item -> item.value().equals("5.0 分")));
    }

    @Test
    void failed_module_returns_no_card_instead_of_empty_state() {
        List<AssistantCard> cards = factory.build(
                snapshot(null, null, null, Block.unloaded(), Block.unloaded()));
        assertTrue(cards.isEmpty(), "读取失败不能伪装成「没有记录」");
    }

    @Test
    void empty_result_returns_an_empty_state_card() {
        List<AssistantCard> cards = factory.build(
                snapshot(null, null, null, Block.of(List.of()), Block.of(List.of())));
        assertEquals(2, cards.size());
        assertTrue(cards.stream().flatMap(card -> card.items().stream())
                .anyMatch(item -> item.value().contains("暂无进行中的退款")));
        assertTrue(cards.stream().flatMap(card -> card.items().stream())
                .anyMatch(item -> item.value().contains("暂无进行中的争议")));
    }

    @Test
    void refund_card_marks_pending_deadline_and_order_link() {
        Refund refund = new Refund(12, 1001, "卖家（被申请人）", "进行中退款", "等待对方答复",
                "质量问题", new BigDecimal("50.00"), BigDecimal.ZERO,
                LocalDateTime.of(2026, 12, 8, 18, 0), null, true, false, false);
        AssistantCard card = only(snapshot(null, null, null, Block.of(List.of(refund)), Block.unloaded()));
        assertEquals("refund", card.type());
        assertEquals("warning", card.tone());
        assertEquals("退款/售后 #12", card.title());
        assertTrue(card.items().stream().anyMatch(item -> item.label().equals("答复截止")));
        assertEquals("order", card.actions().get(0).page());
        assertEquals(List.of("1001"), card.actions().get(0).args());
    }

    @Test
    void card_count_is_capped_at_six() {
        List<Refund> refunds = new ArrayList<>();
        List<Dispute> disputes = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            refunds.add(new Refund(i, 1000 + i, "买家（申请人）", "进行中退款", "已拒绝",
                    "质量问题", new BigDecimal("10.00"), BigDecimal.ZERO, null, null, false, true, false));
            disputes.add(new Dispute(i, 2000 + i, "申请人（买家）", "交易争议", "校园小法庭", "举证中",
                    "质量问题", null, null, LocalDateTime.now(), null, true));
        }
        Credit credit = new Credit(true, new BigDecimal("4.80"), 5, new BigDecimal("9.0"),
                FulfilTier.GOOD, 3, 2, 2, FulfilTier.EXCELLENT, new BigDecimal("10.0"));
        List<AssistantCard> cards = factory.build(snapshot(
                new Wallet(BigDecimal.TEN, BigDecimal.ZERO, List.of()), credit, null,
                Block.of(refunds), Block.of(disputes)));
        assertEquals(AssistantCardFactory.MAX_CARDS, cards.size());
    }

    @Test
    void long_text_is_truncated_to_the_contract_length() {
        Refund refund = new Refund(1, 2, "买家（申请人）", "进行中退款", "已拒绝",
                "质量问题", new BigDecimal("10.00"), BigDecimal.ZERO, null, null, false, true, false);
        AssistantCard card = only(snapshot(null, null, null, Block.of(List.of(refund)), Block.unloaded()));
        for (AssistantCardItem item : card.items()) {
            assertTrue(item.label().length() <= 18);
            assertTrue(item.value().length() <= 48);
            assertTrue(item.hint() == null || item.hint().length() <= 48);
        }
        assertTrue(card.title().length() <= 24);
    }

    private AssistantCard only(AssistantContextSnapshot snapshot) {
        List<AssistantCard> cards = factory.build(snapshot);
        assertEquals(1, cards.size());
        return cards.get(0);
    }

    private AssistantContextSnapshot snapshot(Wallet wallet, Credit credit, Provider provider,
                                              Block<Refund> refunds, Block<Dispute> disputes) {
        return new AssistantContextSnapshot(wallet, credit, provider, refunds, disputes);
    }

    private Entry log(String type, String amount, String balanceAfter) {
        return new Entry(type, new BigDecimal(amount), new BigDecimal(balanceAfter),
                LocalDateTime.of(2026, 12, 7, 10, 30), "备注", 1001L);
    }
}
