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

import java.time.LocalDateTime;

/**
 * 服务档期：一个「具体日期 + 时段」，不是周期性排班。
 *
 * <p>为什么不做排班：排班要处理节假日、临时调整、改期违约，而改期正是本迭代明确不做的事
 * （换时间走取消重下）。一条一行看得见的档期，服务者自己知道还剩哪几个时段，
 * 买家也知道自己在买哪两个小时。
 *
 * <p>{@code orderId} 的唯一约束是「一档只卖一次」的最后一道防线：
 * 帖子行锁负责串行化并发下单，唯一约束负责在锁失效或代码改动时仍然挡住重复售出。
 */
@Entity
@Table(name = "t_service_slot", uniqueConstraints = {
        @UniqueConstraint(name = "uk_service_slot_post_start", columnNames = {"post_id", "start_at"}),
        @UniqueConstraint(name = "uk_service_slot_order", columnNames = "order_id")
})
@Getter
@Setter
public class ServiceSlot {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "post_id", nullable = false)
    private Long postId;

    /** 冗余服务者：查「我的全部档期」不该为了拿 provider 再回表 join trade_post */
    @Column(name = "provider_id", nullable = false)
    private Long providerId;

    @Column(name = "start_at", nullable = false)
    private LocalDateTime startAt;

    @Column(name = "end_at", nullable = false)
    private LocalDateTime endAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ServiceSlotStatus status = ServiceSlotStatus.OPEN;

    @Column(name = "order_id")
    private Long orderId;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();

    @PreUpdate
    void touchUpdatedAt() {
        this.updatedAt = LocalDateTime.now();
    }

    /** 还可被预约：状态 OPEN 且时段尚未开始 */
    public boolean bookable(LocalDateTime now) {
        return status == ServiceSlotStatus.OPEN && startAt != null && startAt.isAfter(now);
    }
}
