package com.campus.bounty.credit;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * S6 信用的全部可调参数。
 *
 * <p>集中成一个配置类的理由不是「以后要改」，而是这些数字会被答辩现场逐条追问
 * （C 为什么是 5、窗口为什么是 90 天）。散在代码里，就只能靠人回忆。
 * 取值依据见规划文档 §6.10 与 S6 计划第二节。
 */
@Component
@ConfigurationProperties(prefix = "app.credit")
@Getter
@Setter
public class CreditProperties {
    /** 口碑分先验权重：等价多少条虚拟评价 */
    private int priorCount = 5;
    /** 口碑分先验均值：新用户得这个分，不是满分也不是零分 */
    private BigDecimal priorMean = new BigDecimal("4.00");
    /** 时间衰减满权重天数 */
    private int decayFullDays = 30;
    /** 口碑分统计窗口，超过即彻底不参与计算 */
    private int reputeWindowDays = 90;
    /** 窗口末尾的残余权重（30→90 天线性降到此值，再往后为 0） */
    private BigDecimal decayFloor = new BigDecimal("0.5");
    /** 有效评价不足此数时展示「暂无评分」；达人榜入榜不再复用本值，见 takerMinReviews */
    private int minSample = 4;
    /** 同一对买卖双方每自然月计分的最大条数 */
    private int pairMonthlyCap = 3;

    /** 悬赏达人榜：完成单量门槛 */
    private int takerMinOrders = 2;
    /** 悬赏达人榜：有效评价门槛。与 minSample 解耦，避免展示门槛抬高曝光门槛 */
    private int takerMinReviews = 2;
    /** 悬赏达人榜展示人数 */
    private int takerBoardSize = 20;

    /** 履约分上下限。允许负值，最严档才有「仅可接 ≤20 元订单」这级威慑 */
    private BigDecimal fulfilCeiling = new BigDecimal("12.0");
    private BigDecimal fulfilFloor = new BigDecimal("-12.0");
    /** 连续两个自然月低于此分，次月重置基线降级 */
    private BigDecimal lowPointsThreshold = new BigDecimal("3.0");
    private BigDecimal resetBaseline = new BigDecimal("12.0");
    private BigDecimal reducedBaseline = new BigDecimal("9.0");

    /** 正向履约事件加分 */
    private BigDecimal completionBonus = new BigDecimal("0.5");
    private BigDecimal earlyBonus = new BigDecimal("0.8");
    /** 提前多少小时完成算「超额履约」 */
    private int earlyLeadHours = 2;
    /** 管理端授予的培训/志愿加分及其每月上限 */
    private BigDecimal trainingBonus = new BigDecimal("2.0");
    private BigDecimal trainingMonthlyBonusCap = new BigDecimal("6.0");

    /** 承诺完成时间：从发帖/下单起算的小时数 */
    private int bountyDueHours = 24;
    /** 服务订单的交付余量：从档期 end_at 起算的小时数，不是从下单时刻起算 */
    private int serviceDueHours = 24;

    /**
     * 校内服务者初筛门槛。
     *
     * <p>四项里前三项是硬门槛，第四项（评价数或完成单量）二选一：
     * 只做过几单但每单都被认真评价的人，和做过很多单但没人评价的人，都该有机会开店。
     *
     * <p>履约分取 6.0 而不是 10.0：6.0 是 GOOD 档下限，含义是「没有明显违约记录」；
     * 要求 10.0 等于只允许满分级的人开店，服务供给会直接归零。
     */
    private BigDecimal providerMinFulfilPoints = new BigDecimal("6.0");
    private BigDecimal providerMinCreditScore = new BigDecimal("4.00");
    private int providerMinReviews = 3;
    private int providerMinOrders = 5;
}
