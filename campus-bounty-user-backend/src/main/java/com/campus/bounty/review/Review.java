package com.campus.bounty.review;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 交易互评。S6 起从「一段文字」变成结构化事实：星级 + 子分 + 标签 + 配图 + 治理状态。
 *
 * <p>{@code score} 可空且没有默认值，这不是偷懒：库里存在 S4/S5 期间产生的一句话评价，
 * 它们从未被打过星。给历史行补 5 分等于平台替用户编造了一次满分，口碑分会集体虚高，
 * 而且不会有任何测试报错。NULL 就是明确的事实——「这条来自没有星级的年代，不参与计分，但仍展示」。
 */
@Entity
@Table(name = "t_review", uniqueConstraints =
        @UniqueConstraint(columnNames = {"order_id", "from_user_id"}))
@Getter
@Setter
public class Review {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "order_id", nullable = false)
    private Long orderId;

    @Column(name = "from_user_id", nullable = false)
    private Long fromUserId;

    @Column(name = "to_user_id", nullable = false)
    private Long toUserId;

    /** 允许为空串（纯打星），但列本身 NOT NULL：改可空要重建表，收益为零 */
    @Column(nullable = false, length = 500)
    private String content;

    /** 综合星级 1-5；NULL 表示 S6 之前的历史评价，不参与口碑分 */
    @Column(columnDefinition = "tinyint")
    private Integer score;

    /**
     * 子分。对外只展示综合分（已拍板口径），所以它们不参与口碑分公式，
     * 只用于让被评价人在自己的信用主页看清「该往哪儿改」。
     */
    @Column(name = "score_quality", columnDefinition = "tinyint")
    private Integer scoreQuality;

    @Column(name = "score_speed", columnDefinition = "tinyint")
    private Integer scoreSpeed;

    @Column(name = "score_attitude", columnDefinition = "tinyint")
    private Integer scoreAttitude;

    /** 逗号分隔，最多 5 个 */
    @Column(length = 200)
    private String tags;

    /** 逗号分隔的 /uploads/ 相对路径，最多 9 张。只收站内路径，防评价墙变图床跳板 */
    @Column(length = 1000)
    private String images;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ReviewStatus status = ReviewStatus.VISIBLE;

    /**
     * 可信度乘子 0.00-1.00。只在写入期（异常信号）与人工处置时变更，
     * 夜间重算只读不写——否则定时任务会把管理员的处置结论覆盖掉。
     */
    @Column(nullable = false, precision = 3, scale = 2)
    private BigDecimal weight = new BigDecimal("1.00");

    /** 命中的异常信号，逗号分隔。仅管理端可见，不发给普通用户 */
    @Column(length = 80)
    private String flags;

    /** 被评价方回复，14 天内最多改 3 次 */
    @Column(length = 500)
    private String reply;

    @Column(name = "replied_at")
    private LocalDateTime repliedAt;

    @Column(name = "reply_edit_count", nullable = false)
    private int replyEditCount;

    /** 追加一次。落在原行而不是新建记录，这样 uk_review_order_user 的语义不变 */
    @Column(name = "append_content", length = 500)
    private String appendContent;

    @Column(name = "appended_at")
    private LocalDateTime appendedAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    /** 是否参与计分：有星级且未被治理动作停用 */
    public boolean isScorable() {
        return score != null && status == ReviewStatus.VISIBLE;
    }
}
