package com.campus.bounty.provider;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ServiceProviderRepository extends JpaRepository<ServiceProvider, Long> {
    Optional<ServiceProvider> findByUserId(Long userId);

    List<ServiceProvider> findByUserIdIn(Collection<Long> userIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select sp from ServiceProvider sp where sp.id = :id")
    Optional<ServiceProvider> findByIdForUpdate(@Param("id") Long id);

    /**
     * 管理端队列。
     *
     * <p>排序把 PENDING 顶到最前：审核台的第一屏应该是「有人在等你」，而不是「按时间排的历史」。
     * 同状态内按提交时间倒序，越早提交没有优先权——越早提交的人已经被等得更久了，
     * 但把他排前面会让驳回重提的人永远沉底，两种口径都不完美，这里选「最近有动作的在前」。
     */
    @Query("""
            select sp from ServiceProvider sp
            left join User u on u.id = sp.userId
            where (:status is null or sp.status = :status)
              and (:kw is null
                   or sp.shopName like %:kw%
                   or u.nickname like %:kw%
                   or u.username like %:kw%)
            order by case when sp.status = com.campus.bounty.provider.ServiceProviderStatus.PENDING
                          then 0 else 1 end asc,
                     sp.appliedAt desc, sp.id desc
            """)
    List<ServiceProvider> search(@Param("status") ServiceProviderStatus status,
                                 @Param("kw") String keyword, Pageable pageable);

    @Query("""
            select count(sp) from ServiceProvider sp
            where (:status is null or sp.status = :status)
            """)
    long countByStatusFilter(@Param("status") ServiceProviderStatus status);

    /** 待审数量：侧栏红点与「今日待办」都从这里取，避免两处各写一个条件 */
    long countByStatus(ServiceProviderStatus status);
}
