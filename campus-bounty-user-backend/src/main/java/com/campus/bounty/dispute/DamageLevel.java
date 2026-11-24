package com.campus.bounty.dispute;

/**
 * 损害程度。规则表用它决定赔付档位；ANY 表示该规则不区分损害程度。
 */
public enum DamageLevel {
    MINOR,
    MODERATE,
    MAJOR,
    SEVERE,
    TOTAL,
    /** 规则行的通配值，不是可选的案件事实 */
    ANY
}
