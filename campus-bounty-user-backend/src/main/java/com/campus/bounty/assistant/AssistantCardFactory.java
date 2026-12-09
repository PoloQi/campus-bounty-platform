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
import com.campus.bounty.assistant.dto.AssistantCardAction;
import com.campus.bounty.assistant.dto.AssistantCardItem;
import com.campus.bounty.credit.FulfilTier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * 快照 → 卡片。
 *
 * <p>卡片为什么由后端生成：模型会编数字。余额、截止时间、案件状态这些必须来自数据库的
 * 事实，一旦让模型转述，就会在「差 0.5 分」和「差 5 分」之间随机漂移。
 * 所以这里的每个数字都是原值，模型只负责解读。
 *
 * <p>所有长度限制都在这里执行：模型与数据库都可能给出超长文本，
 * 而前端只会再截一次——两处都做，是因为谁也不知道下一版前端会不会删掉那层防御。
 */
@Component
@RequiredArgsConstructor
public class AssistantCardFactory {
    static final int MAX_CARDS = 6;
    static final int MAX_ITEMS = 6;
    static final int MAX_TITLE = 24;
    static final int MAX_LABEL = 18;
    static final int MAX_VALUE = 48;
    static final int MAX_HINT = 48;

    private static final String TONE_INFO = "info";
    private static final String TONE_POSITIVE = "positive";
    private static final String TONE_WARNING = "warning";
    private static final String TONE_DANGER = "danger";

    public List<AssistantCard> build(AssistantContextSnapshot snapshot) {
        List<AssistantCard> cards = new ArrayList<>();
        if (snapshot == null) {
            return cards;
        }
        add(cards, walletCard(snapshot.wallet()));
        add(cards, creditCard(snapshot.credit()));
        add(cards, providerCard(snapshot.provider()));
        addRefundCards(cards, snapshot.refunds());
        addDisputeCards(cards, snapshot.disputes());
        addEmptyStates(cards, snapshot);
        return List.copyOf(cards);
    }

    /**
     * 真的什么都没读到具体记录时，给一张空状态卡——它表达的是「查过，确实没有」。
     *
     * <p>但只要已经出了别的卡（钱包、信用、某笔退款），就不再补空状态：
     * 问「小法庭怎么参与」却被塞一张「暂无进行中的退款」，那不是信息，是噪音。
     */
    private void addEmptyStates(List<AssistantCard> cards, AssistantContextSnapshot snapshot) {
        if (!cards.isEmpty()) {
            return;
        }
        add(cards, emptyCard(snapshot.refunds(), "refund", "退款与售后", "暂无进行中的退款",
                action("我的交易", "orders", "buyer")));
        add(cards, emptyCard(snapshot.disputes(), "dispute", "争议案件", "暂无进行中的争议",
                action("评审小法庭", "jury", "mine")));
    }

    private AssistantCard emptyCard(Block<?> block, String type, String title, String value,
                                    AssistantCardAction action) {
        if (block == null || !block.loaded()) {
            return null;
        }
        return new AssistantCard(type, title(title), TONE_INFO,
                List.of(item("当前状态", value, null, true)), List.of(action));
    }

    // ---------------------------------------------------------------- 钱包

    private AssistantCard walletCard(Wallet wallet) {
        if (wallet == null) {
            return null;
        }
        List<AssistantCardItem> items = new ArrayList<>();
        items.add(item("可用余额", AssistantLabels.money(wallet.balance()), null, true));
        items.add(item("冻结中", AssistantLabels.money(wallet.frozen()), "交易在途的托管款", false));
        for (Entry entry : safe(wallet.logs())) {
            if (items.size() >= MAX_ITEMS) {
                break;
            }
            String hint = AssistantLabels.time(entry.at()) + " · 余额 " + AssistantLabels.money(entry.balanceAfter());
            if (entry.orderId() != null) {
                hint = hint + " · 订单 #" + entry.orderId();
            }
            String label = AssistantLabels.walletType(entry.type());
            if (entry.remark() != null) {
                label = label + "·" + entry.remark();
            }
            items.add(item(label, AssistantLabels.signedMoney(entry.amount()), hint, false));
        }
        String tone = wallet.frozen() != null && wallet.frozen().signum() > 0 ? TONE_WARNING : TONE_INFO;
        return new AssistantCard("wallet", title("钱包概览"), tone, items,
                List.of(action("去钱包", "wallet")));
    }

    // ---------------------------------------------------------------- 信用

    private AssistantCard creditCard(Credit credit) {
        if (credit == null) {
            return null;
        }
        List<AssistantCardItem> items = new ArrayList<>();
        String repute = credit.showScore()
                ? AssistantLabels.score(credit.creditScore())
                : "暂无评分（有效评价不足）";
        items.add(item("口碑分", repute, credit.showScore() ? null
                : "有效评价 " + credit.reviewCount() + " 条，达到门槛后才展示分数", true));
        items.add(item("履约分", AssistantLabels.points(credit.fulfilPoints()),
                "当前档位 " + AssistantLabels.tierWithCode(credit.tier()), false));
        items.add(item("完成单量", credit.ordersCompleted() + " 单", null, false));
        items.add(item("有效评价", credit.reviewCount() + " 条", null, false));

        int orderGap = Math.max(0, credit.takerMinOrders() - credit.ordersCompleted());
        int reviewGap = Math.max(0, credit.takerMinReviews() - credit.reviewCount());
        boolean takerReady = orderGap == 0 && reviewGap == 0;
        items.add(item("达人榜门槛", takerReady ? "已满足" : missing(orderGap, reviewGap),
                "要求完成 " + credit.takerMinOrders() + " 单 · 评价 " + credit.takerMinReviews() + " 条",
                false));

        FulfilTier upgrade = credit.upgradeTier();
        if (upgrade == null) {
            items.add(item("升级空间", "已在最高档", null, false));
        } else {
            BigDecimal need = credit.upgradeFloor() == null ? BigDecimal.ZERO
                    : credit.upgradeFloor().subtract(credit.fulfilPoints());
            String value = need.signum() > 0
                    ? "还差 " + AssistantLabels.points(need) + " 到" + AssistantLabels.tier(upgrade)
                    : "已达到" + AssistantLabels.tier(upgrade) + "门槛";
            items.add(item("升级空间", value, null, false));
        }
        String tone = credit.showScore() ? TONE_POSITIVE : TONE_INFO;
        return new AssistantCard("credit", title("信用与达人资格"), tone, items,
                List.of(action("我的信用", "credit"), action("达人榜", "takers")));
    }

    private String missing(int orderGap, int reviewGap) {
        List<String> parts = new ArrayList<>();
        if (orderGap > 0) {
            parts.add("再完成 " + orderGap + " 单");
        }
        if (reviewGap > 0) {
            parts.add("再有 " + reviewGap + " 条评价");
        }
        return "还差：" + String.join("、", parts);
    }

    // ---------------------------------------------------------------- 店铺

    private AssistantCard providerCard(Provider provider) {
        if (provider == null) {
            return null;
        }
        List<AssistantCardItem> items = new ArrayList<>();
        String status = AssistantLabels.providerStatus(provider.status());
        boolean approved = "APPROVED".equals(provider.status());
        items.add(item("申请状态", status, null, true));
        if (provider.shopName() != null) {
            items.add(item("店铺名", provider.shopName(), null, false));
        }
        if (provider.reviewComment() != null) {
            items.add(item("审核意见", provider.reviewComment(), null, false));
        }
        items.add(item("初筛条件", provider.eligible() ? "已满足"
                        : "未满足 " + safe(provider.gaps()).size() + " 项",
                null, false));
        for (Gap gap : safe(provider.gaps())) {
            if (items.size() >= MAX_ITEMS) {
                break;
            }
            items.add(item(gap.label(), gap.current(), "要求 " + gap.required(), false));
        }
        if (approved && items.size() < MAX_ITEMS) {
            items.add(item("经营情况", "在架 " + provider.openServiceCount() + " 个服务",
                    "可约档期 " + provider.bookableSlotCount() + " 个", false));
        }

        String tone;
        if (approved) {
            tone = TONE_POSITIVE;
        } else if ("REJECTED".equals(provider.status()) || "SUSPENDED".equals(provider.status())) {
            tone = TONE_DANGER;
        } else {
            tone = TONE_INFO;
        }
        return new AssistantCard("provider", title("服务者店铺"), tone, items,
                List.of(action("服务者中心", "provider")));
    }

    // ---------------------------------------------------------------- 退款

    private void addRefundCards(List<AssistantCard> cards, Block<Refund> block) {
        if (block == null || !block.loaded() || block.items().isEmpty()) {
            // 读取失败或没有记录都不在这里出卡：前者不能伪装成空集，后者由 build 统一补空状态
            return;
        }
        for (Refund refund : block.items()) {
            if (cards.size() >= MAX_CARDS) {
                return;
            }
            add(cards, refundCard(refund));
        }
    }

    private AssistantCard refundCard(Refund refund) {
        List<AssistantCardItem> items = new ArrayList<>();
        items.add(item("我的角色", refund.myRole(), null, false));
        items.add(item("场景", refund.scope(), refund.reasonCode(), false));
        items.add(item("状态", refund.status(), null, refund.pending()));
        items.add(item("申请金额", AssistantLabels.money(refund.amount()), null, false));
        if (refund.pending()) {
            items.add(item("答复截止", AssistantLabels.time(refund.respondDeadline()),
                    "超时系统按申请金额自动退款", false));
        }
        if (refund.refundedAmount() != null && refund.refundedAmount().signum() > 0) {
            items.add(item("已退金额", AssistantLabels.money(refund.refundedAmount()), null, false));
        }
        if (refund.closedAt() != null && items.size() < MAX_ITEMS) {
            items.add(item("了结时间", AssistantLabels.time(refund.closedAt()), null, false));
        }
        String tone;
        if (refund.pending()) {
            tone = TONE_WARNING;
        } else if (refund.rejected()) {
            tone = TONE_DANGER;
        } else if (refund.refunded()) {
            tone = TONE_POSITIVE;
        } else {
            tone = TONE_INFO;
        }
        return new AssistantCard("refund", title("退款/售后 #" + refund.id()), tone,
                trim(items), List.of(action("查看订单", "order", String.valueOf(refund.orderId()))));
    }

    // ---------------------------------------------------------------- 争议

    private void addDisputeCards(List<AssistantCard> cards, Block<Dispute> block) {
        if (block == null || !block.loaded() || block.items().isEmpty()) {
            return;
        }
        for (Dispute dispute : block.items()) {
            if (cards.size() >= MAX_CARDS) {
                return;
            }
            add(cards, disputeCard(dispute));
        }
    }

    private AssistantCard disputeCard(Dispute dispute) {
        boolean active = dispute.active();
        List<AssistantCardItem> items = new ArrayList<>();
        items.add(item("我的角色", dispute.myRole(), null, false));
        items.add(item("类型", dispute.caseType(), dispute.reasonCode(), false));
        items.add(item("阶段", dispute.stage(), null, false));
        items.add(item("状态", dispute.status(), null, active));
        if (dispute.liability() != null) {
            items.add(item("责任", dispute.liability(), null, false));
        }
        if (active) {
            String label;
            String deadline;
            if (dispute.voteDeadline() != null) {
                label = "投票截止";
                deadline = AssistantLabels.time(dispute.voteDeadline());
            } else if (dispute.respondDeadline() != null) {
                label = "举证截止";
                deadline = AssistantLabels.time(dispute.respondDeadline());
            } else {
                label = "复核截止";
                deadline = AssistantLabels.time(dispute.appealDeadline());
            }
            items.add(item(label, deadline, null, false));
        }
        return new AssistantCard("dispute", title("交易争议"),
                active ? TONE_WARNING : TONE_INFO, trim(items),
                List.of(action("查看案件", "case", String.valueOf(dispute.id()))));
    }

    // ---------------------------------------------------------------- 工具

    private void add(List<AssistantCard> cards, AssistantCard card) {
        if (card != null && cards.size() < MAX_CARDS) {
            cards.add(card);
        }
    }

    private AssistantCardItem item(String label, String value, String hint, boolean emphasis) {
        return new AssistantCardItem(
                AssistantLabels.truncate(blankTo(label, "—"), MAX_LABEL),
                AssistantLabels.truncate(blankTo(value, "—"), MAX_VALUE),
                hint == null ? null : AssistantLabels.truncate(hint, MAX_HINT),
                emphasis);
    }

    private String title(String value) {
        return AssistantLabels.truncate(value, MAX_TITLE);
    }

    private AssistantCardAction action(String label, String page, String... args) {
        return new AssistantCardAction(AssistantLabels.truncate(label, MAX_LABEL), page, List.of(args));
    }

    private List<AssistantCardItem> trim(List<AssistantCardItem> items) {
        return items.size() <= MAX_ITEMS ? items : items.subList(0, MAX_ITEMS);
    }

    private String blankTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private <T> List<T> safe(List<T> list) {
        return list == null ? List.of() : list;
    }
}
