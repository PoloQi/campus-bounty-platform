package com.campus.bounty.dispute;

public enum CaseStatus {
    /** 已受理 */
    OPEN,
    /** 举证答辩期 */
    EVIDENCE,
    /** 小法庭投票中 */
    VOTING,
    /** 裁决单待复核 */
    VERDICT,
    /** 已结案 */
    RESOLVED,
    /** 申请人撤回 */
    WITHDRAWN,
    /** 逐级升级中（余额不足/无人可审等） */
    ESCALATED
}
