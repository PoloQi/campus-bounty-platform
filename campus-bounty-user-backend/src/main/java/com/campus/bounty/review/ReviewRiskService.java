package com.campus.bounty.review;

import com.campus.bounty.trade.TradeOrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 异常评价识别。只做现有限制下真能实现的四个信号。
 *
 * <p><b>刻意不做的（已评估，代价与收益不匹配）：</b>
 * <ul>
 *   <li><b>同设备多账号</b>——全仓不采集 IP / User-Agent / 设备号（{@code JwtAuthFilter}
 *       只解析 token 里的 userId），要做必须先改认证链、加存储、过隐私评估；
 *       而校园网 NAT 下同一出口 IP 约等于同一栋宿舍楼，做出来的结果全是误报。</li>
 *   <li>文本相似度与图片哈希去重——没有相应基础设施（{@code Delivery.digest} 只覆盖交付凭证）。</li>
 *   <li>按评价人自身口碑加权——那会让新号的评价永远低权、老号互刷反而加成，
 *       恰好把要防的问题反过来惩罚给新人。</li>
 * </ul>
 *
 * <p>第四个信号「同对人月内第 4 次起不计分」不在这里处理：它是<b>计分口径</b>而非写入期事实，
 * 只在 {@code ReputeCalculator} 实现一处。写在这里会变成两套限次逻辑，改一个月度窗口就分叉。
 */
@Service
@RequiredArgsConstructor
public class ReviewRiskService {
    private static final BigDecimal HALF_WEIGHT = new BigDecimal("0.50");
    private static final BigDecimal FULL_WEIGHT = new BigDecimal("1.00");
    /** 正文去掉空白后不足这么多字，视为纯打星 */
    private static final int MIN_CONTENT_CHARS = 3;
    private static final int BURST_WINDOW_MINUTES = 10;
    private static final int BURST_THRESHOLD = 3;

    private final ReviewRepository reviewRepository;
    private final TradeOrderRepository orderRepository;

    /**
     * @param weight 写入期已知的可信度乘子
     * @param status 展示与计分许可
     * @param flags  命中的信号，逗号分隔；只有管理端看得到
     */
    public record RiskOutcome(BigDecimal weight, ReviewStatus status, String flags) {
    }

    public RiskOutcome assess(Review draft, LocalDateTime now) {
        List<String> flags = new ArrayList<>();
        BigDecimal weight = FULL_WEIGHT;
        ReviewStatus status = ReviewStatus.VISIBLE;

        if (draft.getContent() == null || draft.getContent().strip().length() < MIN_CONTENT_CHARS) {
            flags.add(ReviewFlags.STAR_ONLY);
            weight = HALF_WEIGHT;
        }
        // 口径必须是「作为服务方交付过」，不是「完成过订单」：
        // 后者把买家也算进去，而能评价就意味着刚完成一笔订单，信号会永远为假。
        //
        // 只标注、不降权。答辩口径 S6-2 要求「1 条 5 星 → 4.17」，而演示里的买家
        // 恰恰都是第一次评价的人——一旦这里砍半，全平台早期评价一律 0.5，
        // 头条分数会变成 4.09，等于用一个弱信号把整套计分口径改掉了。
        if (orderRepository.countDeliveredAsSeller(draft.getFromUserId()) == 0) {
            flags.add(ReviewFlags.NEW_REVIEWER);
        }
        // 只统计「没写内容」的评价。正常用户一次确认多笔订单后连续好评，不该被当成刷评
        long recent = reviewRepository.countRecentLowContent(draft.getToUserId(),
                now.minusMinutes(BURST_WINDOW_MINUTES));
        if (recent + 1 >= BURST_THRESHOLD) {
            flags.add(ReviewFlags.BURST);
            // 突增直接进待审队列，不计分也不展示，等管理员处置
            status = ReviewStatus.PENDING;
            weight = BigDecimal.ZERO;
        }

        return new RiskOutcome(weight, status, flags.isEmpty() ? null : String.join(",", flags));
    }
}
