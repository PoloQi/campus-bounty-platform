package com.campus.bounty.dispute;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface VerdictRepository extends JpaRepository<Verdict, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from Verdict v where v.id = :id")
    Optional<Verdict> findByIdForUpdate(@Param("id") Long id);

    List<Verdict> findByCaseIdOrderByIdDesc(Long caseId);

    List<Verdict> findByStatus(VerdictStatus status);

    /**
     * 只取 id 关系，不取实体本身。
     *
     * <p>加锁顺序要求「订单 → 案件 → 裁决」，所以必须先知道 orderId 才能开始加锁。
     * 如果这步用 findById 去读实体，Hibernate 会把它放进一级缓存；
     * 随后 findByIdForUpdate 命中的是这份缓存，并发下拿到的就是别的线程提交前的旧状态——
     * 幂等判断会失效，同一张单会被执行两次。
     */
    @Query("select v.orderId as orderId, v.caseId as caseId from Verdict v where v.id = :id")
    Optional<VerdictRef> findRefById(@Param("id") Long id);

    interface VerdictRef {
        Long getOrderId();

        Long getCaseId();
    }

    Optional<Verdict> findFirstByCaseIdAndStatusInOrderByIdDesc(Long caseId, Collection<VerdictStatus> statuses);

    List<Verdict> findBySourceAndStatusInAndCreatedAtAfterOrderByCreatedAtDesc(
            VerdictSource source, Collection<VerdictStatus> statuses, LocalDateTime since);

    /** 复核被推翻率的分母：某人复核过的裁决单里，后来又走了复核/被改判的比例 */
    long countByReviewedBy(Long reviewedBy);
}
