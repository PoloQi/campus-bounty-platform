package com.campus.bounty.dispute;

/** 裁决来源。JURY 的裁决单不可被管理员改金额，只能驳回重审。 */
public enum VerdictSource {
    RULE,
    JURY,
    ADMIN,
    TEACHER
}
