package com.campus.bounty.review;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface ReviewRepository extends JpaRepository<Review, Long> {
    List<Review> findByToUserIdOrderByIdDesc(Long toUserId);
    List<Review> findByOrderIdOrderByIdAsc(Long orderId);

    Optional<Review> findByOrderIdAndFromUserId(Long orderId, Long fromUserId);

    boolean existsByOrderIdAndFromUserId(Long orderId, Long fromUserId);

    /**
     * 同一对买卖双方在给定月份窗口内已互评的次数。
     * 口碑分引擎用它把「第 4 次及以后」的权重置 0——计数口径必须以自然月为界，
     * 否则跨月连续交易会被误判成刷单。
     */
    long countByFromUserIdAndToUserIdAndCreatedAtBetween(
            Long fromUserId, Long toUserId, LocalDateTime from, LocalDateTime to);

    /** 被评价人在某时段收到的评价数，突增识别用 */
    long countByToUserIdAndCreatedAtAfter(Long toUserId, LocalDateTime since);
}
