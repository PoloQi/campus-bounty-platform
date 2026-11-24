package com.campus.bounty.dispute;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface VerdictAppealRepository extends JpaRepository<VerdictAppeal, Long> {
    List<VerdictAppeal> findByVerdictIdOrderByIdAsc(Long verdictId);

    List<VerdictAppeal> findByVerdictIdInOrderByIdAsc(java.util.Collection<Long> verdictIds);

    List<VerdictAppeal> findByStatusInOrderByIdDesc(List<VerdictAppealStatus> statuses);

    List<VerdictAppeal> findByStatusOrderByIdDesc(VerdictAppealStatus status);

    /** 每方案件一次：改名次改判后新裁决单会带来新的 verdict_id，必须按案件计数 */
    long countByCaseIdAndApplicantId(Long caseId, Long applicantId);

    long countByCaseIdAndStatusIn(Long caseId, java.util.Collection<VerdictAppealStatus> statuses);

    long countByResultIn(java.util.Collection<VerdictAppealResult> results);

    /** 加锁前只取关系 id，不取实体：实体一旦进了缓存，锁查询也刷不掉旧状态 */
    @Query("select a.caseId as caseId, a.verdictId as verdictId from VerdictAppeal a where a.id = :id")
    Optional<AppealRef> findRefById(@Param("id") Long id);

    interface AppealRef {
        Long getCaseId();

        Long getVerdictId();
    }

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from VerdictAppeal a where a.id = :id")
    Optional<VerdictAppeal> findByIdForUpdate(@Param("id") Long id);
}
