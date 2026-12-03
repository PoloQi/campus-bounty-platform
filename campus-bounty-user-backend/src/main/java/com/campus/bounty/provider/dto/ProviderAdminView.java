package com.campus.bounty.provider.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理端审核队列的一行。
 *
 * <p>同时给出<b>申请时快照</b>与<b>当前信用</b>：
 * 审核员判断的是「他申请那天是什么水平」，执行时又需要知道「他现在有没有出问题」。
 * 只给一份，都会让另一件事变成猜。
 */
public record ProviderAdminView(
        Long id,
        Long userId,
        String username,
        String nickname,
        String avatar,
        String status,
        String shopName,
        String shopIntro,
        String applyReason,
        BigDecimal snapshotCreditScore,
        BigDecimal snapshotFulfilPoints,
        int snapshotOrdersCompleted,
        int snapshotReviewCount,
        BigDecimal creditScore,
        BigDecimal fulfilPoints,
        int ordersCompleted,
        int reviewCount,
        int openServiceCount,
        LocalDateTime appliedAt,
        LocalDateTime reviewedAt,
        Long reviewerId,
        String reviewComment) {

    public record Page(List<ProviderAdminView> items, int page, boolean hasNext, long pendingCount) {
    }
}
