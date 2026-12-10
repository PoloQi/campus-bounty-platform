package com.campus.bounty.dispute.dto;

import com.campus.bounty.dispute.Liability;

import java.math.BigDecimal;

/**
 * 一次规则命中的结果：判给谁、什么责任、按哪条规则的第几版、退多少。
 *
 * <p>判责不再各自拼装 liability / ratio / ruleVersion，而是统一从规则库取这一份，
 * 裁决单、举证、小法庭三条路径引用同一个对象，口径不会分叉。
 *
 * <p>{@code subReasonCode / impactScope} 是命中规则行自己的值（可能是 {@code ANY}），
 * 用来回显「这次是按哪一档口径判的」。刻意用 String 而不是枚举：
 * 规则表里存在 {@code ANY} 这种不是合法枚举的存储值。
 */
public record RuleMatch(
        String ruleCode,
        int ruleVersion,
        Liability liability,
        BigDecimal ratio,
        String factors,
        String subReasonCode,
        String impactScope) {
}
