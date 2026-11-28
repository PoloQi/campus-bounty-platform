package com.campus.bounty.credit.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 悬赏达人榜的一行。
 *
 * <p>榜单必须可识别，被邀请人才找得到；但只暴露 {@code userId} 与展示所需的
 * 昵称、头像、信用统计。学院、专业、年级、联系方式、学号与 username 一律不出现——
 * username 可能是学号，昵称缺失时用「同学 #id」兜底，而不是回退到 username。
 */
public record TakerRowView(int rank, Long userId, String nickname, String avatar,
                           BigDecimal creditScore, int ordersCompleted,
                           BigDecimal ontimeRate, String fulfilTier,
                           List<String> categories) {
}