package com.campus.bounty.dispute.dto;

import com.campus.bounty.dispute.DamageLevel;
import com.campus.bounty.dispute.ImpactScope;
import com.campus.bounty.dispute.Liability;
import com.campus.bounty.dispute.PartyRole;
import com.campus.bounty.dispute.RemedyType;
import com.campus.bounty.dispute.SubReasonCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 管理端案件队列行。
 *
 * <p>刻意不含 appellantId / respondentId / 昵称：队列页只需要"哪个案子、多少钱、
 * 卡在谁那里多久了"。管理员要判责时再进详情页，那时看到的是同一份脱敏视图——
 * 想偏袒熟人得先去别的接口查身份，而查身份是有日志的。
 *
 * <p>三个原因字段在旧案件上为空，管理端展示时退回 {@code damageLevel}。
 */
public record CaseListRow(
        Long id,
        Long orderId,
        String caseType,
        String stage,
        String status,
        String reasonCode,
        BigDecimal amount,
        PartyRole appellantParty,
        LocalDateTime respondDeadline,
        LocalDateTime voteDeadline,
        DamageLevel damageLevel,
        Liability liability,
        boolean lateRespond,
        boolean hasAppeal,
        LocalDateTime createdAt,
        SubReasonCode subReasonCode,
        ImpactScope impactScope,
        RemedyType remedyType) {
}
