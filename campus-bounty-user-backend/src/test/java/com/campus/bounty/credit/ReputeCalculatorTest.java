package com.campus.bounty.credit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 纯数学用例，不建 Spring 上下文。
 *
 * <p>这些数字会被评委当场追问「为什么是 5 和 4.0」，所以它们必须是断言而不是口头承诺：
 * 有人改系数，这里第一时间炸。
 */
class ReputeCalculatorTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 26, 12, 0);

    private final ReputeCalculator calculator = new ReputeCalculator(
            5, new BigDecimal("4.00"), 30, 90, new BigDecimal("0.5"), 3, 4);

    // 分隔符必须换掉：默认逗号会把 "5,5,5,5,1" 拆成 5 列
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            // 场景说明|星级序列|期望分数
            "无评价| |4.00",
            "一条五星|5|4.17",
            "一条一星|1|3.50",
            "四条五星加一星|5,5,5,5,1|4.10",
    })
    void repute_matches_the_formula(String scenario, String stars, String expected) {
        List<ReputeCalculator.Input> inputs = new ArrayList<>();
        int index = 0;
        for (String star : split(stars)) {
            // 必须用不同评价人：同一对人月内只计前 3 次，全填 1L 会让第 4、5 条被限次砍掉，
            // 于是这条用例测的就不再是收缩公式（那是 pair_cap 用例的职责）
            inputs.add(input(++index, Integer.parseInt(star.trim()), 1));
        }

        ReputeCalculator.Result result = calculator.score(inputs, NOW);

        assertEquals(0, result.value().compareTo(new BigDecimal(expected)),
                scenario + " 应得 " + expected + "，实得 " + result.value());
    }

    @Test
    void fifty_five_star_reviews_approve_but_never_reach_full_marks() {
        List<ReputeCalculator.Input> inputs = new ArrayList<>();
        for (int index = 0; index < 50; index++) {
            // 每人一条，避开同对人月内限次
            inputs.add(input(100L + index, 5, 1));
        }

        ReputeCalculator.Result result = calculator.score(inputs, NOW);

        // (5×4.0 + 50×5) / (5 + 50) = 270/55 = 4.91，永远到不了 5.00
        assertEquals(0, result.value().compareTo(new BigDecimal("4.91")));
        assertEquals(50, result.sampleCount());
    }

    @Test
    void single_one_star_does_not_halve_the_score() {
        List<ReputeCalculator.Input> inputs = List.of(
                input(1L, 5, 1), input(2L, 5, 1), input(3L, 5, 1), input(4L, 5, 1), input(5L, 1, 1));

        ReputeCalculator.Result result = calculator.score(inputs, NOW);

        // 收缩效应：C=5 是单条差评杀伤力的上界
        assertTrue(result.value().compareTo(new BigDecimal("4.00")) > 0,
                "四条五星后一条差评不该跌破先验：" + result.value());
    }

    @Test
    void decay_is_linear_between_thirty_and_ninety_days() {
        assertEquals(0, calculator.decay(daysAgo(10), NOW).compareTo(BigDecimal.ONE));
        assertEquals(0, calculator.decay(daysAgo(30), NOW).compareTo(BigDecimal.ONE));
        assertEquals(0, calculator.decay(daysAgo(60), NOW).compareTo(new BigDecimal("0.75")));
        assertEquals(0, calculator.decay(daysAgo(90), NOW).compareTo(new BigDecimal("0.5")));
        assertEquals(0, calculator.decay(daysAgo(91), NOW).compareTo(BigDecimal.ZERO));
    }

    @Test
    void reviews_older_than_window_are_dropped() {
        ReputeCalculator.Result result = calculator.score(List.of(
                input(1L, 1, 1), input(2L, 1, 1), input(3L, 1, 1), input(4L, 1, 100)), NOW);

        // 第 4 条超出 90 天窗口，权重为 0，不计入样本量
        assertEquals(3, result.sampleCount());
        // 3 条不足最小样本量 → 展示层隐藏，但算分值仍然存在
        assertFalse(calculator.showScore(result.sampleCount()));
        assertTrue(calculator.showScore(4));
    }

    @Test
    void fourth_review_from_same_pair_in_a_month_is_zero_weight() {
        List<ReputeCalculator.Input> samePair = List.of(
                input(7L, 1, 1), input(7L, 1, 1), input(7L, 1, 1), input(7L, 5, 1));

        ReputeCalculator.Result result = calculator.score(samePair, NOW);

        // 同对人月内只计前 3 次；第 4 次照样展示，但不进分数
        assertEquals(3, result.sampleCount());
        assertTrue(result.value().compareTo(new BigDecimal("4.00")) < 0,
                "第 4 条五星不该改变分数");
    }

    @Test
    void pair_cap_counts_separate_natural_months() {
        // 跨月的第 4 条应该重新计分：限次口径是「每自然月前 3 次」
        List<ReputeCalculator.Input> spanning = List.of(
                input(7L, 1, 70), input(7L, 1, 70), input(7L, 1, 70), input(7L, 5, 1));

        ReputeCalculator.Result result = calculator.score(spanning, NOW);

        assertEquals(4, result.sampleCount());
    }

    @Test
    void non_positive_weights_fall_back_to_the_prior() {
        // 全部被治理动作置零，或全是窗口外的老评价：Σw=0 必须回到先验，不能 0/0
        List<ReputeCalculator.Input> dead = List.of(
                new ReputeCalculator.Input(1L, NOW, 5, BigDecimal.ZERO),
                input(2L, 5, 200));

        ReputeCalculator.Result result = calculator.score(dead, NOW);

        assertEquals(0, result.value().compareTo(new BigDecimal("4.00")));
        assertEquals(0, result.sampleCount());
    }

    @Test
    void min_sample_hides_the_score_but_not_the_value() {
        ReputeCalculator.Result empty = calculator.score(List.of(), NOW);

        // 陪审门槛要用这个算分值；展示层按 sampleCount 隐藏 —— 两件事不能混
        assertEquals(0, empty.value().compareTo(new BigDecimal("4.00")));
        assertEquals(0, empty.sampleCount());
        assertFalse(calculator.showScore(empty.sampleCount()));
    }

    private ReputeCalculator.Input input(long reviewerId, int score, int ageDays) {
        return new ReputeCalculator.Input(reviewerId, daysAgo(ageDays), score, new BigDecimal("1.00"));
    }

    private LocalDateTime daysAgo(int days) {
        return NOW.minusDays(days);
    }

    private List<String> split(String stars) {
        List<String> values = new ArrayList<>();
        // @CsvSource 会把纯空白列削成 null，「无评价」这一行就是这么进来的
        if (stars == null) {
            return values;
        }
        for (String part : stars.split(",")) {
            if (!part.isBlank()) {
                values.add(part);
            }
        }
        return values;
    }
}
