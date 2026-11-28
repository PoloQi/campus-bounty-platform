package com.campus.bounty.dispute;

/**
 * 责任归属。与 reason_code 正交：同样"未交付"，可能是卖家失联，也可能是买家给错地址。
 */
public enum Liability {
    SELLER,
    BUYER,
    BOTH,
    /** 不可抗力：全额退但不记责任、不扣信用分 */
    FORCE_MAJEURE,
    UNDETERMINED
}
