package com.campus.bounty.credit;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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
 * 用户信用快照，S6 的<b>唯一真值</b>。
 *
 * <p>不做实时聚合：口碑分要 90 天窗口内的全部评价再叠加同对人月内计数，
 * 每个列表页都算一遍会直接打死只有 2 个连接的共享库。
 *
 * <p>{@code t_user.credit_score} 那一列不在这里，也不被任何实体映射——
 * 它在 S4 建好但从未有读者，S6 只把它的默认值对齐为先验 4.00，避免将来有人
 * 误接上后拿到「新号一律满分」。两列并存又互相同步，只会造出「不一致时信谁」的问题。
 */
@Entity
@Table(name = "t_user_credit", uniqueConstraints =
        @UniqueConstraint(name = "uk_user_credit", columnNames = "user_id"))
@Getter
@Setter
public class UserCredit {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** 口碑分 0.00-5.00，贝叶斯收缩后的值。默认即先验均值，不是满分 */
    @Column(name = "credit_score", nullable = false, precision = 3, scale = 2)
    private BigDecimal creditScore = new BigDecimal("4.00");

    /** 参与计分的有效评价数。不足最小样本量时展示层隐藏分数 */
    @Column(name = "review_count", nullable = false)
    private int reviewCount;

    /** 履约分 -12.0~12.0，安准卡校园版；与口碑分是两条独立的轨 */
    @Column(name = "fulfil_points", nullable = false, precision = 4, scale = 1)
    private BigDecimal fulfilPoints = new BigDecimal("12.0");

    /** 履约分所属自然月（2026-11）。月初重置的幂等凭据，重启后重复触发必须无副作用 */
    @Column(name = "point_month", nullable = false, length = 7)
    private String pointMonth;

    /** 无评分时的替代展示：「已完成 N 单」 */
    @Column(name = "orders_completed", nullable = false)
    private int ordersCompleted;

    /** 准时率 %。没有可测的 due_at 时保持 null，而不是假装 100 */
    @Column(name = "ontime_rate", precision = 5, scale = 2)
    private BigDecimal ontimeRate;

    @Column(name = "dispute_rate", precision = 5, scale = 2)
    private BigDecimal disputeRate;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();

    /** H2 不会执行 MySQL 的 ON UPDATE CURRENT_TIMESTAMP，必须由实体自己刷新 */
    @PreUpdate
    void touchUpdatedAt() {
        this.updatedAt = LocalDateTime.now();
    }
}
