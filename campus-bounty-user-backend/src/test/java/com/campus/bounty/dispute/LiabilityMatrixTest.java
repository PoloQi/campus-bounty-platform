package com.campus.bounty.dispute;

import com.campus.bounty.dispute.dto.OpenDisputeReq;
import com.campus.bounty.dispute.dto.RuleMatch;
import com.campus.bounty.dispute.dto.RuleSuggestion;
import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.trade.TradeOrderService;
import com.campus.bounty.trade.TradePost;
import com.campus.bounty.trade.TradePostService;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 判责规则矩阵。
 *
 * <p>这 15 行就是答辩时会被逐条问到的口径：为什么迟到 4 小时退 30% 而不是 50%。
 * 表格写死在测试里不是偷懒——规则库的种子本来就不该随手改，改一行就必须改这里，
 * 强制让"调比例"这件事被看见。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class LiabilityMatrixTest {
    @Autowired RuleSuggestionService suggestionService;
    @Autowired DisputeCaseService caseService;
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired WalletService walletService;
    @Autowired UserService userService;

    @ParameterizedTest(name = "{0} + {1} + {2} → {3} 担责 {4}")
    @CsvSource({
            "NOT_DELIVERED,TOTAL,ANY,SELLER,1.00",
            "LATE,MINOR,ANY,SELLER,0.10",
            "LATE,MODERATE,ANY,SELLER,0.30",
            "LATE,MAJOR,ANY,SELLER,0.50",
            "MISMATCH,MINOR,ANY,SELLER,0.30",
            "MISMATCH,MAJOR,ANY,SELLER,0.50",
            "MISMATCH,SEVERE,ANY,SELLER,1.00",
            "QUALITY,MINOR,ANY,SELLER,0.30",
            "QUALITY,MAJOR,ANY,SELLER,0.50",
            "QUALITY,TOTAL,ANY,SELLER,1.00",
            "DAMAGE,MAJOR,ANY,SELLER,1.00",
            "NO_SHOW,MODERATE,SELLER,SELLER,0.20",
            "NO_SHOW,MODERATE,BUYER,BUYER,0.80",
            "OFF_PLATFORM,ANY,ANY,UNDETERMINED,0.00",
            "ABUSE,ANY,ANY,BUYER,0.00"
    })
    void business_rule_matrix(String reason, String damage, String party, String liability, String ratio) {
        RuleMatch match = suggestionService.matchFor(
                ReasonCode.valueOf(reason), DamageLevel.valueOf(damage), RuleParty.valueOf(party));

        assertEquals(Liability.valueOf(liability), match.liability(), "责任归属不符");
        assertEquals(0, new BigDecimal(ratio).compareTo(match.ratio()), "比例不符：" + match.ratio());
    }

    @Test
    void penny_order_rounds_refund_half_up_not_to_zero() {
        // 0.01 × 0.50 = 0.005，四舍五入到 0.01，否则一分钱的订单永远退不出去
        RuleSuggestion suggestion = suggest("0.01", ReasonCode.QUALITY, DamageLevel.MAJOR);

        assertEquals(0, new BigDecimal("0.01").compareTo(suggestion.getRefundAmount()));
        assertEquals(0, BigDecimal.ZERO.compareTo(suggestion.getReleaseAmount()), "剩余必须是 0，不能是 -0.00");
        assertEquals(0, suggestion.getReleaseAmount().add(suggestion.getRefundAmount())
                .compareTo(new BigDecimal("0.01")), "拆分之后钱要守恒");
    }

    @Test
    void full_ratio_refunds_everything() {
        RuleSuggestion suggestion = suggest("12.34", ReasonCode.MISMATCH, DamageLevel.SEVERE);

        assertEquals(0, new BigDecimal("12.34").compareTo(suggestion.getRefundAmount()));
        assertEquals(0, BigDecimal.ZERO.compareTo(suggestion.getReleaseAmount()));
    }

    @Test
    void zero_ratio_keeps_money_with_seller() {
        // 引导私下交易：平台不担保，全额放款但记信用事件
        RuleSuggestion suggestion = suggest("9.99", ReasonCode.OFF_PLATFORM, DamageLevel.MAJOR);

        assertEquals(0, BigDecimal.ZERO.compareTo(suggestion.getRefundAmount()));
        assertEquals(0, new BigDecimal("9.99").compareTo(suggestion.getReleaseAmount()));
    }

    @Test
    void two_decimal_rounding_is_stable() {
        // 3.33 × 0.30 = 0.999 → 1.00；放款 2.33，两者相加仍是 3.33
        RuleSuggestion suggestion = suggest("3.33", ReasonCode.MISMATCH, DamageLevel.MINOR);

        assertEquals(0, new BigDecimal("1.00").compareTo(suggestion.getRefundAmount()));
        assertEquals(0, new BigDecimal("2.33").compareTo(suggestion.getReleaseAmount()));
        assertEquals(0, suggestion.getRefundAmount().add(suggestion.getReleaseAmount())
                .compareTo(new BigDecimal("3.33")));
    }

    private RuleSuggestion suggest(String price, ReasonCode reason, DamageLevel damage) {
        User buyer = register("matrix_buyer");
        User seller = register("matrix_seller");
        walletService.recharge(buyer.getId(), new BigDecimal(price).add(new BigDecimal("100.00")));
        PublishReq request = new PublishReq();
        request.setTitle("规则矩阵 " + price);
        request.setDescription("规则矩阵用例");
        request.setPrice(new BigDecimal(price));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder pending = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        TradeOrder order = orderService.accept(pending.getId(), seller.getId());
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, reason, damage, "规则矩阵用例"));
        return suggestionService.suggest(dispute.getId(), damage, RuleParty.ANY);
    }

    private User register(String prefix) {
        return userService.register(prefix + "_" + System.nanoTime(), "123456", "123456", "矩阵测试");
    }
}
