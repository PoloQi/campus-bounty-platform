package com.campus.bounty.credit;

import com.campus.bounty.review.ReviewRepository;
import com.campus.bounty.trade.TradeOrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 口碑分重算。
 *
 * <p>两个入口共用同一条批量路径：
 * <ul>
 *   <li>写完评价/处置完申诉后调 {@link #recalcOne}，<b>由调用方事务包含</b>——
 *       这样「评价已提交但分数没跟上」这个中间态根本不存在，答辩演示也能当场看到分数动。</li>
 *   <li>夜间任务分页调 {@link #recalcPage} 处理时间衰减。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class CreditRecalcService {
    private final ReviewRepository reviewRepository;
    private final TradeOrderRepository orderRepository;
    private final UserCreditRepository userCreditRepository;
    private final FulfilService fulfilService;
    private final CreditProperties properties;

    @Transactional
    public int recalcOne(Long userId) {
        return recalc(List.of(userId));
    }

    @Transactional
    public int recalcPage(Collection<Long> userIds) {
        return recalc(userIds);
    }

    /** @return 实际写库的用户数；常态下一轮重算应该几乎为 0 */
    private int recalc(Collection<Long> requested) {
        Set<Long> targets = new LinkedHashSet<>(requested);
        if (targets.isEmpty()) {
            return 0;
        }
        LocalDateTime now = LocalDateTime.now();
        List<ReviewScoreRow> rows = reviewRepository.findScoringRows(targets,
                now.minusDays(properties.getReputeWindowDays()));

        Map<Long, List<ReviewScoreRow>> byTarget = new HashMap<>();
        for (ReviewScoreRow row : rows) {
            byTarget.computeIfAbsent(row.toUserId(), key -> new ArrayList<>()).add(row);
        }
        Map<Long, SellerOrderRow> stats = new HashMap<>();
        for (SellerOrderRow row : orderRepository.sellerOrderStats(targets)) {
            stats.put(row.sellerId(), row);
        }

        Map<Long, UserCredit> existing = new HashMap<>();
        for (UserCredit credit : userCreditRepository.findByUserIdIn(targets)) {
            existing.put(credit.getUserId(), credit);
        }
        // 补行必须在批量 UPDATE 之前落库：JPQL 批量更新绕过持久化上下文，
        // 未 flush 的 insert 对它不可见，那些用户就会一条更新都拿不到
        boolean created = false;
        for (Long userId : targets) {
            if (!existing.containsKey(userId)) {
                userCreditRepository.save(fulfilService.newSnapshot(userId));
                created = true;
            }
        }
        if (created) {
            userCreditRepository.flush();
        }

        ReputeCalculator calculator = ReputeCalculator.from(properties);
        int changed = 0;
        for (Long userId : targets) {
            UserCredit credit = existing.get(userId);
            ReputeCalculator.Result result = calculator.score(
                    byTarget.getOrDefault(userId, List.of()).stream().map(ReviewScoreRow::toInput).toList(), now);
            SellerOrderRow stat = stats.get(userId);
            int completed = stat == null ? 0 : (int) stat.completedCount();
            BigDecimal onTime = decimal(stat == null ? null : stat.onTimeRate());
            BigDecimal disputes = decimal(stat == null ? null : stat.disputeRate());

            if (credit != null && unchanged(credit, result.value(), result.sampleCount(), completed, onTime, disputes)) {
                continue;
            }
            userCreditRepository.updateRepute(userId, result.value(), result.sampleCount(),
                    completed, onTime, disputes, now);
            changed++;
        }
        return changed;
    }

    private boolean unchanged(UserCredit credit, BigDecimal score, int reviewCount, int completed,
                              BigDecimal onTimeRate, BigDecimal disputeRate) {
        return credit.getCreditScore().compareTo(score) == 0
                && credit.getReviewCount() == reviewCount
                && credit.getOrdersCompleted() == completed
                && same(credit.getOntimeRate(), onTimeRate)
                && same(credit.getDisputeRate(), disputeRate);
    }

    /** 两个「没测到」必须算相等，否则每轮重算都会写一次空更新，夜间任务的写入行数就白涨 */
    private boolean same(BigDecimal left, BigDecimal right) {
        if (left == null || right == null) {
            return left == right;
        }
        return left.compareTo(right) == 0;
    }

    /**
     * 准时率列是 DECIMAL(5,2)。这里不做四舍五入以外的加工——
     * 计算口径已经在 SellerOrderRow 里定过一次，二次加工会让展示值和存储值来自两处。
     */
    private BigDecimal decimal(Double value) {
        return value == null ? null : BigDecimal.valueOf(value).setScale(2, java.math.RoundingMode.HALF_UP);
    }
}
