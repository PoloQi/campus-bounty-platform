package com.campus.bounty.dispute;

import com.campus.bounty.credit.FulfilService;
import com.campus.bounty.credit.FulfilTier;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 评审资格判定。从 {@link JuryService} 抽出来，是因为 S7 的邀请候选要按同样的口径批量筛人。
 *
 * <p>条件只写这一处：单用户入口（资格审查、投票前校验）与批量候选查询必须给出
 * 同一个答案，否则会出现「大厅说你有资格，邀请却从不发给你」这种无法解释的裂缝。
 */
@Service
@RequiredArgsConstructor
public class JuryEligibilityService {
    /** 默认口径：完成 3 单。实际取值见 {@link JuryProperties#getMinCompletedOrders()} */
    static final long MIN_COMPLETED_ORDERS = 3;
    /** 评审门槛：评价分与履约分。刻意不含 verify_status（PB-55 已砍，校园内使用） */
    static final BigDecimal MIN_REPUTE = new BigDecimal("4.0");
    static final int SUSPEND_DAYS = 30;

    private final UserRepository userRepository;
    private final JurorStatRepository statRepository;
    private final TradeOrderRepository orderRepository;
    private final FulfilService fulfilService;
    private final JuryProperties juryProperties;

    /** 平台级不合格原因；null 表示可以参评 */
    public String globalReason(Long userId) {
        User user = userRepository.findById(userId).orElse(null);
        if (user == null || !"STUDENT".equals(user.getRole()) || !"ACTIVE".equals(user.getStatus())) {
            return "当前账号不具备评审资格";
        }
        long minOrders = Math.max(0, juryProperties.getMinCompletedOrders());
        if (statRepository.countCompletedOrders(userId) < minOrders) {
            return "完成至少 " + minOrders + " 笔订单后才可参与评审";
        }
        // S6 起门槛用真实分数。注意用的是<b>算分值</b>而不是「展示分」：
        // 一个 0 条评价的人算分值恰为先验 4.00，刚好过线——这是设计，
        // 否则门槛会在一夜之间把所有人都挡在外面。
        // 反过来，长期被差评的人即使完成单数够也进不来。
        FulfilService.Summary credit = fulfilService.summaryOf(userId);
        if (credit.repute().compareTo(MIN_REPUTE) < 0) {
            return "评价分不足 " + MIN_REPUTE.toPlainString() + "，暂不能参与评审";
        }
        if (!credit.tier().juryAllowed()) {
            // 数字取自档位定义本身，不在这里再写一遍 6.0——否则改档位会漏改文案
            return "履约分不足 " + FulfilTier.GOOD.floor().toPlainString() + " 分，暂不能参与评审";
        }
        if (statRepository.findByUserId(userId).map(JurorStat::getSuspendedUntil)
                .map(until -> until.isAfter(LocalDateTime.now())).orElse(false)) {
            return "评审资格仍在暂停期";
        }
        return null;
    }

    /** 案件级不合格原因：平台级 + 当事人 + 历史交易回避 */
    public String caseReason(DisputeCase dispute, Long userId) {
        String global = globalReason(userId);
        if (global != null) {
            return global;
        }
        if (dispute.isParticipant(userId)) {
            return "争议当事人不能评审自己的案件";
        }
        if (orderRepository.findCounterparties(partiesOf(dispute)).contains(userId)) {
            return "你与当事人存在历史交易，需要回避本案";
        }
        return null;
    }

    public static List<Long> partiesOf(DisputeCase dispute) {
        List<Long> parties = new ArrayList<>();
        parties.add(dispute.getAppellantId());
        if (dispute.getRespondentId() != null) {
            parties.add(dispute.getRespondentId());
        }
        return parties;
    }

    /**
     * 公开待评列表用的一次性判定：平台级资格只算一次，逐案只查当事人与历史交易。
     *
     * <p>列表里每个案件都重算一遍平台级资格，等于对 2 连接池连发几十次用户+信用查询；
     * 而这些条件与案件无关，一次就够。
     */
    public CaseFilter filterFor(Long userId) {
        return new CaseFilter(globalReason(userId), userId, orderRepository);
    }

    /** 逐案过筛的小工具。持有已算好的平台级结论，避免重复读用户与信用行。 */
    public static final class CaseFilter {
        private final String globalReason;
        private final Long userId;
        private final TradeOrderRepository orderRepository;

        CaseFilter(String globalReason, Long userId, TradeOrderRepository orderRepository) {
            this.globalReason = globalReason;
            this.userId = userId;
            this.orderRepository = orderRepository;
        }

        /** @return null 表示该案对他可见可评 */
        public String reasonFor(DisputeCase dispute) {
            if (globalReason != null) {
                return globalReason;
            }
            if (dispute.isParticipant(userId)) {
                return "争议当事人不能评审自己的案件";
            }
            if (orderRepository.findCounterparties(partiesOf(dispute)).contains(userId)) {
                return "你与当事人存在历史交易，需要回避本案";
            }
            return null;
        }

        /** 平台级结论。公开列表先看它，没资格就不必逐案再过一遍 */
        public String globalReason() {
            return globalReason;
        }
    }
}
