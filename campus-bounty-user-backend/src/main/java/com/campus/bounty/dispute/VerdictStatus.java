package com.campus.bounty.dispute;

/**
 * 裁决单状态。PENDING → APPROVED → EXECUTED 是唯一的执行路径；
 * 任何一步都不能跳过，这是 maker-checker 的全部意义。
 */
public enum VerdictStatus {
    PENDING,
    APPROVED,
    REJECTED,
    EXECUTED
}
