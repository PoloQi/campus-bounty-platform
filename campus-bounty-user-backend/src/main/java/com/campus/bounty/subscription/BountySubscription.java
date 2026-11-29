package com.campus.bounty.subscription;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 一条新单订阅。
 *
 * <p>三项条件都是选填，但不能全空——「全空」等于订阅整个大厅，
 * 那不是订阅，是把推送关掉再打开。由接口层拒绝。
 *
 * <p>{@code enabled} 默认关闭：没有行就完全静默。订阅是加速器，不是看单门槛，
 * 所以不能因为「没订阅」就让用户看不到大厅。
 */
@Entity
@Table(name = "t_bounty_subscription")
@Getter
@Setter
public class BountySubscription {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(length = 50)
    private String keyword;

    @Column(length = 30)
    private String category;

    @Column(name = "min_amount", precision = 10, scale = 2)
    private BigDecimal minAmount;

    @Column(nullable = false, columnDefinition = "tinyint")
    private boolean enabled = true;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();

    /** H2 不执行 MySQL 的 ON UPDATE CURRENT_TIMESTAMP，时间必须由实体自己刷新 */
    @PreUpdate
    void touchUpdatedAt() {
        this.updatedAt = LocalDateTime.now();
    }
}
