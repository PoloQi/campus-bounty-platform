package com.campus.bounty.dispute;

/**
 * 复核结论。与申请状态区分开：状态是「这张申请现在在哪」，
 * 结论是「复核人怎么判的」。UPHELD 维持、REJECTED 不予受理，两者都不动钱。
 */
public enum VerdictAppealResult {
    UPHELD,
    OVERTURNED,
    PARTIAL,
    REJECTED;

    /** 需要改判、要动钱的结论 */
    public boolean changesMoney() {
        return this == OVERTURNED || this == PARTIAL;
    }
}
