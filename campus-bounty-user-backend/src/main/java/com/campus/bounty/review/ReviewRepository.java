package com.campus.bounty.review;

import com.campus.bounty.credit.ReviewScoreRow;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Optional;
import java.util.List;
import java.util.Optional;

public interface ReviewRepository extends JpaRepository<Review, Long> {
    List<Review> findByToUserIdOrderByIdDesc(Long toUserId);

    /**
     * 评价墙排序：有图有文的排前面，被折叠的沉到最后，同组内仍按时间倒序。
     *
     * <p>HIDDEN 直接在 SQL 层排除，而不是带着状态发给前端过滤——
     * 虚假评价的正文本身不该再流通出去。
     */
    @Query("""
            select r from Review r
            where r.toUserId = :userId
              and r.status <> com.campus.bounty.review.ReviewStatus.HIDDEN
            order by case when r.images is not null and r.images <> ''
                            and length(r.content) >= 15 then 0 else 1 end asc,
                     case when r.status = com.campus.bounty.review.ReviewStatus.FOLDED then 1 else 0 end asc,
                     r.id desc
            """)
    List<Review> findWallFor(@Param("userId") Long userId);
    List<Review> findByOrderIdOrderByIdAsc(Long orderId);

    /** 管理端待审队列：命中突增等信号、未经申诉就进这里 */
    List<Review> findByStatusOrderByIdDesc(ReviewStatus status);

    long countByStatus(ReviewStatus status);

    /** 平均星级只算有星且仍在展示范围内的行；历史无星评价不在分母里 */
    @Query("""
            select avg(r.score) from Review r
            where r.score is not null and r.status = com.campus.bounty.review.ReviewStatus.VISIBLE
            """)
    Double averageVisibleScore();

    boolean existsByOrderIdAndFromUserId(Long orderId, Long fromUserId);

    /**
     * 处置评价必须加锁读。两名管理员同时点「处理」时，
     * 不加锁会让同一条评价被处置两次，后一次可能把 FOLDED 覆盖成 HIDDEN。
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Review r where r.id = :id")
    Optional<Review> findByIdForUpdate(@Param("id") Long id);

    /**
     * 同一对买卖双方在给定月份窗口内已互评的次数。
     * 口碑分引擎用它把「第 4 次及以后」的权重置 0——计数口径必须以自然月为界，
     * 否则跨月连续交易会被误判成刷单。
     */
    long countByFromUserIdAndToUserIdAndCreatedAtBetween(
            Long fromUserId, Long toUserId, LocalDateTime from, LocalDateTime to);

    /**
     * 被评价人在某时段收到的<b>无实质内容</b>评价数，突增识别用。
     *
     * <p>突增只统计没写内容的评价：一次性确认几笔订单、连着给好评是校园场景的正常使用，
     * 按条数一刀切会把最常见的行为判成刷评——误报会淹没真信号，
     * 还会让正常卖家永远凑不满最小样本量。刷评的特征是「量大且没实质内容」。
     */
    @Query("""
            select count(r) from Review r
            where r.toUserId = :userId and r.createdAt > :since
              and (r.content is null or length(trim(r.content)) < 8)
            """)
    long countRecentLowContent(@Param("userId") Long userId, @Param("since") LocalDateTime since);

    /**
     * 一页用户的计分事实，<b>一条查询</b>取完。
     *
     * <p>逐用户聚合会退化成 N+1：50 个用户 × 每页一次往返，在只有 2 个连接的共享库上
     * 直接把夜间任务变成前台请求的等待队列。按 toUserId 批量取，回到 Java 侧分组计算。
     *
     * <p>过滤条件是口径本身，不能交给调用方忘记：score 为 NULL 的是 S6 之前的历史评价，
     * 非 VISIBLE 的已被治理动作停用计分。
     */
    @Query("""
            select new com.campus.bounty.credit.ReviewScoreRow(
                   r.toUserId, r.fromUserId, r.score, r.weight, r.createdAt)
            from Review r
            where r.toUserId in :targets
              and r.score is not null
              and r.status = com.campus.bounty.review.ReviewStatus.VISIBLE
              and r.createdAt >= :since
            order by r.toUserId, r.createdAt
            """)
    List<ReviewScoreRow> findScoringRows(@Param("targets") Collection<Long> targets,
                                         @Param("since") LocalDateTime since);
}
