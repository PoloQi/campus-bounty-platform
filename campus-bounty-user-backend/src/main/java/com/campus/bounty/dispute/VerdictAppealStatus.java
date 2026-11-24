package com.campus.bounty.dispute;

/**
 * 复核申请的受理状态。终态直接复用受理结论，
 * 不另开一列「是否已处理」——两个字段表达同一件事，迟早会不一致。
 */
public enum VerdictAppealStatus {
    PENDING,
    REVIEWING,
    UPHELD,
    OVERTURNED,
    PARTIAL,
    REJECTED;

    public boolean terminal() {
        return this == UPHELD || this == OVERTURNED || this == PARTIAL || this == REJECTED;
    }
}
