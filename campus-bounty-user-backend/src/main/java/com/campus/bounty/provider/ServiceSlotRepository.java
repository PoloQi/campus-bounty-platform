package com.campus.bounty.provider;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ServiceSlotRepository extends JpaRepository<ServiceSlot, Long> {
    List<ServiceSlot> findByPostIdOrderByStartAtAsc(Long postId);

    List<ServiceSlot> findByPostIdAndStatusOrderByStartAtAsc(Long postId, ServiceSlotStatus status);

    List<ServiceSlot> findByProviderIdAndStatusOrderByStartAtAsc(Long providerId, ServiceSlotStatus status);

    List<ServiceSlot> findByProviderIdOrderByStartAtAsc(Long providerId);

    List<ServiceSlot> findByPostIdInOrderByStartAtAsc(Collection<Long> postIds);

    Optional<ServiceSlot> findByOrderId(Long orderId);

    /**
     * 锁一条档期。
     *
     * <p>锁顺序固定为「帖子 → 档期」：帖锁先拿到，档期锁后拿，
     * 全局只有这一个方向。反过来写会与同时购买同一帖的两个请求构成环路。
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from ServiceSlot s where s.id = :id")
    Optional<ServiceSlot> findByIdForUpdate(@Param("id") Long id);

    /**
     * 同一帖内时段重叠检测：{@code existing.start < newEnd && existing.end > newStart}。
     *
     * <p>只比 start_at 不够——「9:00-12:00」与「10:00-11:00」的开始时间不同但确实冲突，
     * 那会让服务者一天卖出两份重叠的时间。
     */
    @Query("""
            select count(s) from ServiceSlot s
            where s.postId = :postId
              and s.status <> com.campus.bounty.provider.ServiceSlotStatus.CLOSED
              and s.startAt < :endAt
              and s.endAt > :startAt
            """)
    long countOverlapping(@Param("postId") Long postId,
                          @Param("startAt") LocalDateTime startAt,
                          @Param("endAt") LocalDateTime endAt);

    /**
     * 列表页批量取「最近可约」。
     *
     * <p>一次查完所有在售帖的 OPEN 档期，由调用方按 postId 取第一条，
     * 避免每张卡片各查一次——大厅一页 12 张，就是 12 次往返。
     */
    @Query("""
            select s from ServiceSlot s
            where s.postId in :postIds
              and s.status = com.campus.bounty.provider.ServiceSlotStatus.OPEN
              and s.startAt > :now
            order by s.postId asc, s.startAt asc
            """)
    List<ServiceSlot> findBookableForPosts(@Param("postIds") Collection<Long> postIds,
                                           @Param("now") LocalDateTime now);

    /** 服务下架时关掉该帖全部 OPEN 档期；BOOKED 不动，随订单处理 */
    @Modifying
    @Query("""
            update ServiceSlot s set s.status = com.campus.bounty.provider.ServiceSlotStatus.CLOSED,
                   s.updatedAt = :now
            where s.postId = :postId
              and s.status = com.campus.bounty.provider.ServiceSlotStatus.OPEN
            """)
    int closeOpenByPostId(@Param("postId") Long postId, @Param("now") LocalDateTime now);

    /** 服务者暂停时连在架服务一起下架，档期同步关闭 */
    @Modifying
    @Query("""
            update ServiceSlot s set s.status = com.campus.bounty.provider.ServiceSlotStatus.CLOSED,
                   s.updatedAt = :now
            where s.providerId = :providerId
              and s.status = com.campus.bounty.provider.ServiceSlotStatus.OPEN
            """)
    int closeOpenByProviderId(@Param("providerId") Long providerId, @Param("now") LocalDateTime now);
}
