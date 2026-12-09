package com.campus.bounty.assistant;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 一次提问的只读数据快照。
 *
 * <p>这是<b>白名单</b>，不是实体映射：每个字段都是 {@code AssistantContextService} 逐项挑出来的，
 * 原始实体（{@code Wallet}、{@code RefundClaim}、{@code DisputeCase}）在映射完就丢掉。
 * 这样「不小心把整个实体塞进 Prompt」在类型层面就不可能发生。
 *
 * <p>{@code refunds.loaded=false} 与「查到 0 条」是两件事：前者是读取失败，后者是真空集。
 * 把它们混为一谈，用户会看到「暂无退款」而实际上系统只是没读到。
 */
public record AssistantContextSnapshot(
        Wallet wallet,
        Credit credit,
        Provider provider,
        Block<Refund> refunds,
        Block<Dispute> disputes) {

    /** 空快照：纯规则答疑时使用，Prompt 会换成「本次没有读取任何账户数据」段 */
    public static AssistantContextSnapshot empty() {
        return new AssistantContextSnapshot(null, null, null, Block.unloaded(), Block.unloaded());
    }

    /** 一段可能读取失败的列表 */
    public record Block<T>(boolean loaded, List<T> items) {
        public static <T> Block<T> unloaded() {
            return new Block<>(false, List.of());
        }

        public static <T> Block<T> of(List<T> items) {
            return new Block<>(true, items == null ? List.of() : List.copyOf(items));
        }
    }

    public record Wallet(BigDecimal balance, BigDecimal frozen, List<Entry> logs) {
    }

    public record Entry(String type, BigDecimal amount, BigDecimal balanceAfter,
                        LocalDateTime at, String remark, Long orderId) {
    }

    /**
     * @param showScore   有效评价是否够最小样本量；false 时不得输出原始口碑分
     * @param upgradeTier 更高一档的档位；{@code null} 表示已在最高档
     * @param upgradeFloor 更高一档的门槛分，卡片用它算「还差几分」
     */
    public record Credit(boolean showScore, BigDecimal creditScore, int reviewCount,
                         BigDecimal fulfilPoints, com.campus.bounty.credit.FulfilTier tier,
                         int ordersCompleted, int takerMinOrders, int takerMinReviews,
                         com.campus.bounty.credit.FulfilTier upgradeTier, BigDecimal upgradeFloor) {
    }

    /**
     * @param gaps 初筛条件；只保留未满足的，最多 4 条
     */
    public record Provider(String status, String shopName, String reviewComment, boolean eligible,
                           List<Gap> gaps, boolean canPublish, int openServiceCount, int bookableSlotCount) {
    }

    public record Gap(String label, String current, String required) {
    }

    /**
     * @param pending  等我或等对方答复
     * @param rejected 已被拒绝（可以申请平台介入）
     * @param refunded 钱已经退出来了
     */
    public record Refund(long id, long orderId, String myRole, String scope, String status,
                         String reasonCode, BigDecimal amount, BigDecimal refundedAmount,
                         LocalDateTime respondDeadline, LocalDateTime closedAt,
                         boolean pending, boolean rejected, boolean refunded) {
    }

    /**
     * @param active 仍在程序中（受理、举证、投票、待复核、升级处理）
     */
    public record Dispute(long id, long orderId, String myRole, String caseType, String stage, String status,
                          String reasonCode, String liability, LocalDateTime respondDeadline,
                          LocalDateTime voteDeadline, LocalDateTime appealDeadline, boolean active) {
    }
}
