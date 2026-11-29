package com.campus.bounty.credit.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 悬赏达人榜的一行。
 *
 * <p>榜单必须可识别，被邀请人才找得到；但只暴露 {@code userId} 与展示所需的
 * 昵称、头像、信用统计。学院、专业、年级、联系方式、学号与 username 一律不出现——
 * username 可能是学号，昵称缺失时用「同学 #id」兜底，而不是回退到 username。
 *
 * <p>S7 起它不再只是荣誉墙：{@code invitable} 与接单余量让「从榜上直接邀请」
 * 成为一条可走通的动线，而不必先记住一个人再去别处找入口。
 */
public record TakerRowView(int rank, Long userId, String nickname, String avatar,
                           BigDecimal creditScore, int ordersCompleted,
                           BigDecimal ontimeRate, String fulfilTier,
                           List<String> categories,
                           int recentCompleted30d, int activeOrders, int concurrentLimit,
                           boolean invitable, LocalDateTime lastActiveAt) {
}
