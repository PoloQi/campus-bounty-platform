package com.campus.bounty.provider.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 我的服务者状态。
 *
 * <p>{@code status} 为 null 表示<b>从未申请</b>。前端据此区分三种首屏：
 * 未申请 → 引导申请；驳回/暂停 → 显示原因与整改提示；通过 → 店铺与档期管理。
 *
 * <p>{@code gaps} 把「差在哪」逐条列出来。只回一句「你不符合条件」，
 * 用户既不知道该做什么，也会反复提交同样的申请。
 */
public record ProviderView(
        Long id,
        Long userId,
        String status,
        String shopName,
        String shopIntro,
        String coverUrl,
        String applyReason,
        LocalDateTime appliedAt,
        LocalDateTime reviewedAt,
        String reviewComment,
        BigDecimal creditScore,
        BigDecimal fulfilPoints,
        int reviewCount,
        int ordersCompleted,
        boolean eligible,
        List<Gap> gaps,
        boolean canPublish,
        int openServiceCount,
        int bookableSlotCount) {

    /** 一条初筛条件：过了没有、现在多少、要求多少。都用展示字符串，避免「3 单」和「4.00 分」混在一个数值类型里 */
    public record Gap(String key, String label, String current, String required, boolean met) {
    }
}
