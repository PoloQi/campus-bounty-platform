package com.campus.bounty.provider.dto;

import java.math.BigDecimal;

/**
 * 服务者摘要，挂在服务帖详情与店铺页上。
 *
 * <p>不含审核意见与申请说明：那两样是「他和管理员之间的事」，
 * 放在买家看得见的详情页等于把一次驳回公开示众。
 *
 * <p>{@code showScore} 沿用信用的最小样本量规则：评价不够时展示「已完成 N 单」而不是 4.00 分，
 * 否则每个新店看起来都是满分。
 */
public record ProviderSummary(Long userId, String shopName, String shopIntro, String status,
                              BigDecimal creditScore, boolean showScore, BigDecimal fulfilPoints,
                              int reviewCount, int ordersCompleted, BigDecimal ontimeRate) {
}
