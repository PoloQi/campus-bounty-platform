package com.campus.bounty.subscription;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;

/**
 * 每日汇总计数。
 *
 * <p>超过单推上限之后，同一人同一天只保留一条通知，内容里的条数递增。
 * 唯一键 (user_id, digest_date) 让「并发两次匹配」也不会生成两条汇总。
 */
@Entity
@Table(name = "t_subscription_digest", uniqueConstraints =
        @UniqueConstraint(name = "uk_subscription_digest", columnNames = {"user_id", "digest_date"}))
@Getter
@Setter
public class SubscriptionDigest {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "digest_date", nullable = false)
    private LocalDate digestDate;

    @Column(name = "item_count", nullable = false)
    private int itemCount;

    /** 汇总通知的 id：同一天后续累加只改这一条 */
    @Column(name = "notification_id")
    private Long notificationId;
}
