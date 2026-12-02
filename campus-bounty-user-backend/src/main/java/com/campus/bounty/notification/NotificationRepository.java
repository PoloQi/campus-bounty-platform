package com.campus.bounty.notification;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;

public interface NotificationRepository extends JpaRepository<Notification, Long> {
    List<Notification> findByUserIdOrderByIdDesc(Long userId);

    boolean existsByUserIdAndTypeAndRefIdAndCreatedAtGreaterThanEqual(
            Long userId, String type, Long refId, LocalDateTime createdAt);

    /** 社区互动去重：同一个人对同一条内容的同一种动作，当天只提醒一次 */
    boolean existsByUserIdAndTypeAndRefIdAndActorIdAndCreatedAtGreaterThanEqual(
            Long userId, String type, Long refId, Long actorId, LocalDateTime createdAt);

    /** 当日某类型的推送条数：订阅的每日上限用它判断「该不该合并成汇总」 */
    long countByUserIdAndTypeAndCreatedAtGreaterThanEqual(Long userId, String type, LocalDateTime since);
}
