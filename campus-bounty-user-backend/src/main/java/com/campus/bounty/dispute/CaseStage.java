package com.campus.bounty.dispute;

/**
 * 五层纠纷漏斗。升级只能逐级，不能跳级；每一跳都写 stage，形成可回放的时间线。
 */
public enum CaseStage {
    /** 规则自动裁决 */
    L1,
    /** 校园小法庭 */
    L2,
    /** 管理员双人复核 */
    L3,
    /** 指导教师终审 */
    L4
}
