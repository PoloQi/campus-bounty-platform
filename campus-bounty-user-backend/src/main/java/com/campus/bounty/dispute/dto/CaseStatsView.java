package com.campus.bounty.dispute.dto;

import lombok.Data;

import java.util.Map;

/**
 * 判责看板。
 *
 * <p>三个比率的分母各不相同，所以每个字段都要能单独解释——混用同一个分母
 * 会得出"商责率 30%、推翻率 130%"这种自相矛盾的数字：
 * <ul>
 *   <li>商责率 = 已执行裁决中卖家担责 / 已执行裁决数；</li>
 *   <li>逾期率 = 已结案案件中逾期未答辩 / 已结案案件数；</li>
 *   <li>推翻率 = 复核结果为改判的申请数 / 已执行裁决数（分母为 0 时返回 0）。</li>
 * </ul>
 */
@Data
public class CaseStatsView {
    private long totalCases;
    /** 百分比，0-100 */
    private double sellerLiableRate;
    /** 百分比，0-100 */
    private double lateRespondRate;
    /** 百分比，0-100 */
    private double overturnRate;
    /** 按争议事由的分布 */
    private Map<String, Long> byReason;

    /** 三个分母单独下发，前端 tooltip 才能说清"这个百分比是按什么算的" */
    private long executedVerdicts;
    private long closedCases;
    private long overturnedAppeals;
}
