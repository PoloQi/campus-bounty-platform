package com.campus.bounty.credit;

import com.campus.bounty.credit.dto.HonorRowView;
import com.campus.bounty.credit.dto.JurorLevel;
import com.campus.bounty.dispute.JuryTaskRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 评审成长与匿名表彰榜。
 *
 * <p>榜单不兑换任何金钱或分数：S4 已经用现金奖励有效评审，这里再叠一层就是双重计价，
 * 而且一旦上榜有好处，就会有人为名次刷票。
 *
 * <p>展示只到「席位 + 等级 + 数量 + 一致率」为止。学院、联系方式、案件当事人身份
 * 一律不出现在这个页面上（合规红线：个人信息不得公开展示）。
 */
@Service
@RequiredArgsConstructor
public class HonorBoardService {
    /** 低于此有效评审数不评级、不入榜 */
    static final int MIN_EFFECTIVE_REVIEWS = 5;
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private final JuryTaskRepository taskRepository;

    @Transactional(readOnly = true)
    public List<HonorRowView> board(YearMonth month) {
        List<JuryFactRow> facts = taskRepository.findEffectiveFacts(
                month.atDay(1).atStartOfDay(), month.plusMonths(1).atDay(1).atStartOfDay());

        Map<Long, int[]> tally = new LinkedHashMap<>();
        for (JuryFactRow fact : facts) {
            int[] counters = tally.computeIfAbsent(fact.jurorId(), key -> new int[2]);
            counters[0]++;
            if (fact.agreed()) {
                counters[1]++;
            }
        }

        List<Ranked> ranked = new ArrayList<>();
        for (Map.Entry<Long, int[]> entry : tally.entrySet()) {
            int total = entry.getValue()[0];
            if (total < MIN_EFFECTIVE_REVIEWS) {
                continue;
            }
            BigDecimal rate = BigDecimal.valueOf(entry.getValue()[1])
                    .divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP);
            ranked.add(new Ranked(total, rate));
        }

        // 名次只看数量与一致率，不看是谁——所以排序完就丢掉身份，席位号即名次
        ranked.sort(Comparator.comparingInt((Ranked row) -> row.reviews).reversed()
                .thenComparing(row -> row.agreeRate, Comparator.reverseOrder()));

        List<HonorRowView> rows = new ArrayList<>();
        for (int index = 0; index < ranked.size(); index++) {
            Ranked row = ranked.get(index);
            rows.add(new HonorRowView(index + 1, "席位 " + (index + 1),
                    JurorLevel.of(row.reviews, row.agreeRate), row.reviews, row.agreeRate));
        }
        return rows;
    }

    /** 本人视角的等级：不足最小样本一律见习，不做排名 */
    public JurorLevel levelOf(int effectiveReviews, BigDecimal agreeRate) {
        return effectiveReviews < MIN_EFFECTIVE_REVIEWS
                ? JurorLevel.TRAINEE : JurorLevel.of(effectiveReviews, agreeRate);
    }

    /** 一致率折算成百分数，供页面显示 */
    public BigDecimal percentage(BigDecimal agreeRate) {
        return agreeRate == null ? BigDecimal.ZERO : agreeRate.multiply(HUNDRED).setScale(1, RoundingMode.HALF_UP);
    }

    private record Ranked(int reviews, BigDecimal agreeRate) {
    }
}
