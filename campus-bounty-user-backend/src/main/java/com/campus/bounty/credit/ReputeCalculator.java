package com.campus.bounty.credit;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 口碑分：贝叶斯收缩 + 时间衰减 + 可信度加权。
 *
 * <p>刻意写成不依赖 Spring、不碰数据库的纯函数：全部数学只在这里出现一次，
 * 单测不需要建上下文就能覆盖边界，也就不会出现「服务层再算一遍、两处口径分叉」。
 *
 * <p>公式：{@code score = (C·m + Σ(w_i·s_i)) / (C + Σw_i)}
 * <ul>
 *   <li>C=5 —— 等价 5 条虚拟评价。它直接决定单条差评的最大杀伤：n=0 时一条 1 星
 *       只能把 4.00 拉到 3.50，打不穿，这就是「一条恶意差评不能一击致命」的实现方式。</li>
 *   <li>m=4.0 —— 新号起步「不差但未满」，抑制新号虚高。</li>
 *   <li>Σw=0 时返回 m，不抛异常也不返回 0.00：n=0 与「评价全被折叠」都应落到先验。</li>
 * </ul>
 */
public final class ReputeCalculator {
    private static final BigDecimal ONE = BigDecimal.ONE;
    private static final int WEIGHT_SCALE = 4;

    private final int priorCount;
    private final BigDecimal priorMean;
    private final int decayFullDays;
    private final int windowDays;
    private final BigDecimal decayFloor;
    private final int pairMonthlyCap;
    private final int minSample;

    public ReputeCalculator(int priorCount, BigDecimal priorMean, int decayFullDays, int windowDays,
                            BigDecimal decayFloor, int pairMonthlyCap, int minSample) {
        this.priorCount = priorCount;
        this.priorMean = priorMean;
        this.decayFullDays = decayFullDays;
        this.windowDays = windowDays;
        this.decayFloor = decayFloor;
        this.pairMonthlyCap = pairMonthlyCap;
        this.minSample = minSample;
    }

    public static ReputeCalculator from(CreditProperties properties) {
        return new ReputeCalculator(properties.getPriorCount(), properties.getPriorMean(),
                properties.getDecayFullDays(), properties.getReputeWindowDays(),
                properties.getDecayFloor(), properties.getPairMonthlyCap(), properties.getMinSample());
    }

    /** 一条评价的原始事实。createdAt 而不是 ageDays，是为了让月份分组和衰减用同一个时间基准 */
    public record Input(Long reviewerId, LocalDateTime createdAt, int score, BigDecimal weight) {
    }

    /**
     * @param value 算分值，始终有值（可能被展示层隐藏）
     * @param sampleCount 有效计分量，决定要不要展示
     */
    public record Result(BigDecimal value, int sampleCount) {
    }

    /** 时间衰减：≤full 满权重，full→window 线性降到 floor，超出窗口为 0 */
    public BigDecimal decay(LocalDateTime createdAt, LocalDateTime now) {
        long age = ChronoUnit.DAYS.between(createdAt.toLocalDate(), now.toLocalDate());
        if (age <= decayFullDays) {
            return ONE.setScale(WEIGHT_SCALE, RoundingMode.UNNECESSARY);
        }
        if (age > windowDays) {
            return BigDecimal.ZERO.setScale(WEIGHT_SCALE, RoundingMode.UNNECESSARY);
        }
        BigDecimal span = BigDecimal.valueOf(windowDays - decayFullDays);
        BigDecimal elapsed = BigDecimal.valueOf(age - decayFullDays);
        BigDecimal drop = ONE.subtract(decayFloor).multiply(elapsed).divide(span, WEIGHT_SCALE, RoundingMode.HALF_UP);
        return ONE.subtract(drop).setScale(WEIGHT_SCALE, RoundingMode.HALF_UP);
    }

    /**
     * 同一对买卖双方每自然月只计前 N 次，第 N+1 次起权重置 0。
     *
     * <p>这一步必须在乘时间衰减<b>之前</b>做：先衰减再截断会让「本月第 4 条」
     * 因为权重变小而挤掉本该计分的前 3 条，等于用旧评价惩罚新评价。
     * 保留的是该月最早的 N 条——与美团「仅计取前 3 次」同义。
     */
    public List<Input> applyPairCap(List<Input> raw) {
        Map<String, Integer> seen = new HashMap<>();
        List<Input> ordered = new ArrayList<>(raw);
        ordered.sort(Comparator.comparing(Input::createdAt));
        List<Input> capped = new ArrayList<>(ordered.size());
        for (Input input : ordered) {
            String key = input.reviewerId() + ":" + YearMonth.from(input.createdAt());
            int count = seen.merge(key, 1, Integer::sum);
            capped.add(count <= pairMonthlyCap ? input
                    : new Input(input.reviewerId(), input.createdAt(), input.score(), BigDecimal.ZERO));
        }
        return capped;
    }

    public Result score(List<Input> raw, LocalDateTime now) {
        int sampleCount = 0;
        BigDecimal weightedTotal = BigDecimal.ZERO;
        BigDecimal weightSum = BigDecimal.ZERO;
        for (Input input : applyPairCap(raw)) {
            BigDecimal effective = input.weight().multiply(decay(input.createdAt(), now))
                    .setScale(WEIGHT_SCALE, RoundingMode.HALF_UP);
            if (effective.signum() <= 0) {
                continue;
            }
            weightSum = weightSum.add(effective);
            weightedTotal = weightedTotal.add(effective.multiply(BigDecimal.valueOf(input.score())));
            sampleCount++;
        }
        if (weightSum.signum() == 0) {
            return new Result(priorMean.setScale(2, RoundingMode.HALF_UP), 0);
        }
        BigDecimal priorWeight = BigDecimal.valueOf(priorCount);
        BigDecimal value = priorWeight.multiply(priorMean).add(weightedTotal)
                .divide(priorWeight.add(weightSum), 2, RoundingMode.HALF_UP);
        return new Result(value, sampleCount);
    }

    /**
     * 展示判定。注意「不展示」不等于「不存在」：陪审资格用的是 {@link Result#value()}，
     * 一个 0 条评价的人算分值恰为 4.00，恰好过线——这是设计，不是漏洞。
     */
    public boolean showScore(int sampleCount) {
        return sampleCount >= minSample;
    }
}
