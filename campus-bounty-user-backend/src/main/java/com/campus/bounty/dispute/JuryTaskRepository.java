package com.campus.bounty.dispute;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface JuryTaskRepository extends JpaRepository<JuryTask, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from JuryTask t where t.id = :id")
    Optional<JuryTask> findByIdForUpdate(@Param("id") Long id);

    List<JuryTask> findByCaseIdOrderByIdAsc(Long caseId);

    Optional<JuryTask> findByCaseIdAndJurorId(Long caseId, Long jurorId);

    List<JuryTask> findByJurorIdAndVoteIsNullOrderByExpireAtAsc(Long jurorId);

    long countByCaseIdAndVote(Long caseId, PartyRole vote);

    long countByCaseId(Long caseId);
}
