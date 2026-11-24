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

    Optional<Verdict> findFirstByCaseIdAndStatusInOrderByIdDesc(Long caseId, Collection<VerdictStatus> statuses);

    List<Verdict> findBySourceAndStatusInAndCreatedAtAfterOrderByCreatedAtDesc(
            VerdictSource source, Collection<VerdictStatus> statuses, LocalDateTime since);

    /** 复核被推翻率的分母：某人复核过的裁决单里，后来又走了复核/被改判的比例 */
    long countByReviewedBy(Long reviewedBy);
}
