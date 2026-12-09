package com.campus.bounty.credit;

import com.campus.bounty.common.BizException;
import com.campus.bounty.trade.TradeOrder;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Set;
import java.util.Optional;

/**
 * 履约分（12 分制安准卡）的唯一写入口。
 *
 * <p>刻意不注入 WalletService：履约分只用「接单上限、发布额度、曝光、陪审资格」表达后果，
 * 一分都不对应钱。培训加分若发钱、超时若罚款，性质就变成平台对学生行使处罚权，
 * 那是合规红线（见 S6 计划 Global Constraints）。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class FulfilService {
    /** 这三类事件即便有效增量为 0 也要落流水：它们记的是「发生过什么」，不是「分数变了多少」 */
    private static final Set<String> ALWAYS_WRITE = Set.of(
            CreditEvent.EVENT_RESET, CreditEvent.EVENT_JURY, CreditEvent.EVENT_JURY_AGREE);

    private final UserCreditRepository userCreditRepository;
    private final CreditEventRepository creditEventRepository;
    private final CreditProperties properties;
    private final EntityManager entityManager;

    /**
     * 取快照，缺行则补。
     *
     * <p>缺行不代表低分，按满配处理：S6 之前的存量用户没做过任何错事，
     * 不能因为迁移没覆盖到就被限单。补行同时保住「t_user_credit 行数 == 用户数」这条不变量。
     */
    @Transactional
    public UserCredit ensure(Long userId) {
        Optional<UserCredit> existing = userCreditRepository.findByUserId(userId);
        if (existing.isPresent()) {
            return existing.get();
        }
        UserCredit created = newSnapshot(userId);
        return userCreditRepository.save(created);
    }

    /** 新快照的初值：先验均值 + 满额履约分 + 当月 */
    public UserCredit newSnapshot(Long userId) {
        UserCredit credit = new UserCredit();
        credit.setUserId(userId);
        credit.setCreditScore(properties.getPriorMean());
        credit.setFulfilPoints(properties.getResetBaseline());
        credit.setPointMonth(YearMonth.now().toString());
        return credit;
    }

    /**
     * 履约分的<b>唯一</b>写入点。
     *
     * <p>三件事在这里一次做完，缺一个都会留下无法解释的账：
     * <ol>
     *   <li>加锁并回读——不刷新就会把加减分算在旧快照上（S5 的 JurorStat 丢票就是这么来的）；</li>
     *   <li>夹到上下限之间，并把<b>实际生效值</b>写进流水，而不是申请值。
     *       只有夹完的值进账，{@code 12 + Σ(delta) == 当前分} 才恒成立；</li>
     *   <li>按来源单据幂等——同一张处罚单不能被折算两次。</li>
     * </ol>
     *
     * <p>本方法不发一分钱、不罚一分钱：履约分的后果只有接单上限、发布额度、
     * 大厅曝光与陪审资格（合规红线，见 S6 计划 §九）。
     */
    @Transactional
    public UserCredit apply(Long userId, String eventType, BigDecimal rawDelta,
                            String refType, Long refId, String note) {
        if (userId == null || rawDelta == null) {
            return null;
        }
        if (refId != null && creditEventRepository
                .existsByUserIdAndRefTypeAndRefIdAndEventType(userId, refType, refId, eventType)) {
            // 已折算过。重放会把同一次违约扣两遍，而违约方毫无察觉
            return userCreditRepository.findByUserId(userId).orElse(null);
        }
        UserCredit credit = lock(userId);
        BigDecimal before = credit.getFulfilPoints();
        BigDecimal after = clamp(before.add(rawDelta));
        BigDecimal effective = after.subtract(before);
        if (effective.signum() == 0 && !ALWAYS_WRITE.contains(eventType)) {
            // 满分时的正向事件不写流水：否则账本会被「什么都没发生」的记录淹掉
            return credit;
        }
        credit.setFulfilPoints(after);
        userCreditRepository.save(credit);
        record(userId, CreditEvent.TRACK_FULFIL, eventType, effective, after, refType, refId, note);
        return credit;
    }

    /**
     * 订单完成时的正向履约事件。
     *
     * <p><b>超时不扣分</b>：超时只是「没拿到加分」，真要扣分必须经 S5 的判责程序
     * （{@code LATE} 规则的 MINOR/MAJOR 档位恰好就是 −3/−6）。
     * 让时钟直接定罪，等于推翻整个 S5 建立的「裁决要有人举证」链条。
     */
    @Transactional
    public void onOrderCompleted(TradeOrder order) {
        if (order == null || order.getSellerId() == null) {
            return;
        }
        LocalDateTime dueAt = order.getDueAt();
        LocalDateTime doneAt = order.getConfirmedAt();
        if (dueAt == null || doneAt == null) {
            // 没有可信基准就不产生时间判断，也不回填一个假基准
            return;
        }
        if (doneAt.isAfter(dueAt)) {
            return;
        }
        boolean early = !doneAt.isAfter(dueAt.minusHours(properties.getEarlyLeadHours()));
        apply(order.getSellerId(), early ? CreditEvent.EVENT_EARLY : CreditEvent.EVENT_ON_TIME,
                early ? properties.getEarlyBonus() : properties.getCompletionBonus(),
                "ORDER", order.getId(), early ? "提前完成交付" : "按时交付完成");
    }

    /**
     * 月度重置。<b>幂等靠持久化的 {@code point_month}</b>，不靠内存标志——
     * 服务重启或调度重跑都会再次触发同一个月，内存标志在那两种情况下都会失效，
     * 结果是把人重置两次、并把账本 Σ(delta) 打破。
     *
     * @return true 表示该用户被降级（连续两月低于阈值），供调度层发通知
     */
    @Transactional
    public boolean resetMonth(Long userId, YearMonth month) {
        UserCredit credit = lock(userId);
        String target = month.toString();
        if (target.equals(credit.getPointMonth())) {
            return false;
        }
        BigDecimal previous = credit.getFulfilPoints();
        boolean demoted = isTwoConsecutiveLow(credit, month, previous);
        BigDecimal baseline = demoted ? properties.getReducedBaseline() : properties.getResetBaseline();

        credit.setFulfilPoints(baseline);
        credit.setPointMonth(target);
        userCreditRepository.save(credit);
        record(userId, CreditEvent.TRACK_FULFIL, CreditEvent.EVENT_RESET,
                baseline.subtract(previous), baseline, null, null,
                demoted ? "连续两月履约分过低，本月基线降为 " + baseline : "月度重置");
        return demoted;
    }

    /**
     * 上月末的值就是当前快照（重置前没人写过它）；上上月末只能从流水里回捞。
     * 只在「上月已经低于阈值」这个窄条件下才回捞，避免给全体用户各发两条查询。
     */
    private boolean isTwoConsecutiveLow(UserCredit credit, YearMonth month, BigDecimal previous) {
        if (previous.compareTo(properties.getLowPointsThreshold()) >= 0) {
            return false;
        }
        LocalDateTime before = month.minusMonths(1).atDay(1).atStartOfDay();
        return creditEventRepository
                .findFirstByUserIdAndTrackAndCreatedAtLessThanOrderByIdDesc(credit.getUserId(),
                        CreditEvent.TRACK_FULFIL, before)
                .map(CreditEvent::getScoreAfter)
                .filter(value -> value.compareTo(properties.getLowPointsThreshold()) < 0)
                .isPresent();
    }

    /**
     * 管理端授予培训/志愿加分，每月上限在此拦，不发钱。
     *
     * <p>刻意不带幂等键：这里没有天然的来源单据——若拿 adminId 当键，
     * 同一名管理员对同一用户就永远只能授予一次，第二个月的加分会被静默吞掉。
     * 重复点击的后果由每月上限兜住。
     */
    @Transactional
    public UserCredit grantTrainingBonus(Long userId, String note) {
        BigDecimal granted = creditEventRepository
                .sumTrainingDeltaSince(userId, YearMonth.now().atDay(1).atStartOfDay());
        BigDecimal room = properties.getTrainingMonthlyBonusCap().subtract(nz(granted));
        if (room.signum() <= 0) {
            throw new BizException("本月培训加分已达上限 " + properties.getTrainingMonthlyBonusCap());
        }
        BigDecimal delta = properties.getTrainingBonus().min(room);
        return apply(userId, CreditEvent.EVENT_TRAINING, delta, "ADMIN", null, note);
    }

    /** 改判后冲正：把某张处罚单造成的扣分原路退回 */
    @Transactional
    public void reverse(Long userId, BigDecimal creditDelta, Long penaltyId, String note) {
        if (userId == null || creditDelta == null || creditDelta.signum() >= 0) {
            return;
        }
        apply(userId, CreditEvent.EVENT_REVERSAL, creditDelta.negate(), "PENALTY", penaltyId, note);
    }

    /** 评审事实：delta 恒为 0，只记不加分。S4 已经用现金奖励评审，再叠分数就是双重计价 */
    @Transactional
    public void recordJuryFact(Long userId, Long caseId, boolean agreed) {
        String eventType = agreed ? CreditEvent.EVENT_JURY_AGREE : CreditEvent.EVENT_JURY;
        // 一案「每人」一次。键里漏掉 userId，第二名陪审员的事实就会被第一名那条挡掉
        if (creditEventRepository.existsByUserIdAndRefTypeAndRefIdAndEventType(
                userId, "CASE", caseId, eventType)) {
            return;
        }
        // 一案一人一次。取快照只为拿 scoreAfter 做展示，不改任何分数，因此不加锁
        BigDecimal current = userCreditRepository.findByUserId(userId)
                .map(UserCredit::getFulfilPoints).orElse(properties.getResetBaseline());
        record(userId, CreditEvent.TRACK_JURY, eventType, BigDecimal.ZERO, current,
                "CASE", caseId, agreed ? "评审意见与终局一致" : "参与评审");
    }

    private void record(Long userId, String track, String eventType, BigDecimal delta, BigDecimal scoreAfter,
                        String refType, Long refId, String note) {
        CreditEvent event = new CreditEvent();
        event.setUserId(userId);
        event.setTrack(track);
        event.setEventType(eventType);
        event.setDelta(delta);
        event.setScoreAfter(scoreAfter);
        event.setRefType(refType);
        event.setRefId(refId);
        event.setNote(note);
        creditEventRepository.save(event);
    }

    /**
     * 加锁并<b>回读</b>。
     *
     * <p>Hibernate 对已在持久化上下文里的实体执行锁定查询时只加锁、不刷新状态。
     * 本类的调用链天然会先无锁读一次（资格判定、权益检查），不刷新就会丢分。
     */
    private UserCredit lock(Long userId) {
        return userCreditRepository.findByUserIdForUpdate(userId).map(this::reloadUnderLock)
                .orElseGet(() -> userCreditRepository.save(newSnapshot(userId)));
    }

    private UserCredit reloadUnderLock(UserCredit credit) {
        entityManager.refresh(credit, LockModeType.PESSIMISTIC_WRITE);
        return credit;
    }

    private BigDecimal clamp(BigDecimal value) {
        return value.min(properties.getFulfilCeiling()).max(properties.getFulfilFloor());
    }

    private BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    /**
     * 读某人当前的信用摘要。只读不加锁——它落在接单/发帖/资格判定的热路径上，
     * 为一行快照加锁会把并发成本转嫁给每个正常用户；而档位本身一天才变一次，
     * 读到略旧的值无害（真正改分的 {@link #apply} 才加锁）。
     *
     * <p>缺行按「先验评价分 + 最高档」处理：缺行是迁移覆盖问题，不是劣迹。
     */
    public Summary summaryOf(Long userId) {
        return userCreditRepository.findByUserId(userId)
                .map(credit -> new Summary(credit.getCreditScore(), credit.getFulfilPoints(),
                        credit.getReviewCount(), credit.getReviewCount() >= properties.getMinSample(),
                        FulfilTier.of(credit.getFulfilPoints())))
                .orElseGet(() -> new Summary(properties.getPriorMean(), null, 0,
                        false, FulfilTier.of(null)));
    }

    /**
     * @param showScore 有效评价是否够最小样本量。
     *                  「不展示」与「不存在」是两件事：算分值始终有值，资格判定要用它，
     *                  展示层按样本量隐藏。
     */
    public record Summary(BigDecimal repute, BigDecimal fulfilPoints, int reviewCount,
                          boolean showScore, FulfilTier tier) {
    }

    /**
     * 完成单量。读快照上的冗余列而不是 count 订单：
     * 智能助手每次提问都可能用到它，一个 count 换一个已经算好的字段不划算。
     *
     * <p>缺行返回 0——「没有快照」等于「还没有成交记录」，不是错误。
     */
    public int ordersCompleted(Long userId) {
        return userCreditRepository.findByUserId(userId).map(UserCredit::getOrdersCompleted).orElse(0);
    }

    /** 账本恒等式校验用：某条轨上全部实际生效增量之和 */
    public BigDecimal ledgerSum(Long userId, String track) {
        BigDecimal sum = creditEventRepository.sumDelta(userId, track);
        return sum == null ? BigDecimal.ZERO : sum;
    }
}
