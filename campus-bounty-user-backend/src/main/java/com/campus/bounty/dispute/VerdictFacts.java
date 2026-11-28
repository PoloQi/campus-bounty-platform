package com.campus.bounty.dispute;

import java.math.BigDecimal;

/**
 * 裁决时认定的「事实」：谁担责、损害多重、依据哪条规则的第几版、按什么比例。
 *
 * <p>把这四项单独成对象而不是散在参数里，是为了让调用方无法只填一半——
 * liability 和 damageLevel 是判责的两条腿，缺一条就只能退回拍脑袋。
 *
 * <p>{@code ruleCode} 为空表示管理员手工裁决（金额为锚）；非空表示引用规则库（比例为锚）。
 */
public record VerdictFacts(
        Liability liability,
        DamageLevel damageLevel,
        String ruleCode,
        Integer ruleVersion,
        BigDecimal ratio) {

    /** 全空表示调用方没有提供判责事实，走兼容路径 */
    public boolean isAbsent() {
        return liability == null && damageLevel == null && ruleCode == null && ratio == null;
    }
}
