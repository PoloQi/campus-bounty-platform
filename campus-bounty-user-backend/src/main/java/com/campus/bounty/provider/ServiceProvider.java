package com.campus.bounty.provider;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 校内服务者的店铺与资格记录，<b>一人一行</b>。
 *
 * <p>为什么不是「商家」：服务者仍然是学生，靠信用门槛与学生身份自动初筛 + 管理员人工复核，
 * 不需要营业执照、对公账户与类目资质。整张表只是一张「他能不能挂牌」的凭证，
 * 交易本身仍走 {@code trade_post} / {@code trade_order}，资金仍走 {@code wallet}。
 *
 * <p>信用快照（snapshot_*）是审核时点的事实副本，不是实时值：管理员三天后看这条申请，
 * 应该看到「他当时是多少分」，而不是「他现在被扣成多少分」。实时值由
 * {@code FulfilService.summaryOf} 单独取。
 */
@Entity
@Table(name = "t_service_provider", uniqueConstraints =
        @UniqueConstraint(name = "uk_service_provider_user", columnNames = "user_id"))
@Getter
@Setter
public class ServiceProvider {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ServiceProviderStatus status = ServiceProviderStatus.PENDING;

    @Column(name = "shop_name", nullable = false, length = 40)
    private String shopName;

    @Column(name = "shop_intro", length = 200)
    private String shopIntro;

    /** 店铺封面，只存 /uploads/ 相对路径；null 使用前端默认插画 */
    @Column(name = "cover_url", length = 200)
    private String coverUrl;

    @Column(name = "apply_reason", length = 300)
    private String applyReason;

    @Column(name = "snapshot_credit_score", nullable = false, precision = 3, scale = 2)
    private BigDecimal snapshotCreditScore = BigDecimal.ZERO;

    @Column(name = "snapshot_fulfil_points", nullable = false, precision = 4, scale = 1)
    private BigDecimal snapshotFulfilPoints = BigDecimal.ZERO;

    @Column(name = "snapshot_orders_completed", nullable = false)
    private int snapshotOrdersCompleted;

    @Column(name = "snapshot_review_count", nullable = false)
    private int snapshotReviewCount;

    @Column(name = "applied_at", nullable = false)
    private LocalDateTime appliedAt = LocalDateTime.now();

    @Column(name = "reviewed_at")
    private LocalDateTime reviewedAt;

    @Column(name = "reviewer_id")
    private Long reviewerId;

    @Column(name = "review_comment", length = 200)
    private String reviewComment;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();

    /** H2 不会执行 MySQL 的 ON UPDATE CURRENT_TIMESTAMP，必须由实体自己刷新 */
    @PreUpdate
    void touchUpdatedAt() {
        this.updatedAt = LocalDateTime.now();
    }

    /** 只有 APPROVED 能挂牌。其余状态（含被暂停）一律不可发布服务 */
    public boolean canPublish() {
        return status == ServiceProviderStatus.APPROVED;
    }
}
