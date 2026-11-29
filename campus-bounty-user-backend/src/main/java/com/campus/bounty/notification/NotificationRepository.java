package com.campus.bounty.notification;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;

public interface NotificationRepository extends JpaRepository<Notification, Long> {
    List<Notification> findByUserIdOrderByIdDesc(Long userId);

    boolean existsByUserIdAndTypeAndRefIdAndCreatedAtGreaterThanEqual(
            Long userId, String type, Long refId, LocalDateTime createdAt);

    /** 当日某类型的推送条数：订阅的每日上限用它判断「该不该合并成汇总」 */
    long countByUserIdAndTypeAndCreatedAtGreaterThanEqual(Long userId, String type, LocalDateTime since);
}
