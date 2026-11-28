package com.campus.bounty.dispute;

/**
 * 裁决单状态。PENDING → APPROVED → EXECUTED 是唯一的执行路径；
 * 任何一步都不能跳过，这是 maker-checker 的全部意义。
 */
public enum VerdictStatus {
    PENDING,
    APPROVED,
    REJECTED,
    EXECUTED,
    /**
     * 已被改判替代。不复用 REJECTED：驳回是「这张单不成立」，
     * 被替代是「这张单成立过、但结论被推翻了」，混在一起会污染驳回率。
     */
    SUPERSEDED
}
