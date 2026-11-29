package com.campus.bounty.dispute;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface JuryInviteRepository extends JpaRepository<JuryInvite, Long> {
    Optional<JuryInvite> findByCaseIdAndJurorId(Long caseId, Long jurorId);

    List<JuryInvite> findByCaseIdOrderByIdAsc(Long caseId);

    List<JuryInvite> findByCaseIdAndStatusOrderByIdAsc(Long caseId, JuryInviteStatus status);

    long countByCaseIdAndStatus(Long caseId, JuryInviteStatus status);

    /** 首轮已推过的人，次轮必须排除 */
    @Query("select i.jurorId from JuryInvite i where i.caseId = :caseId")
    List<Long> findInvitedJurorIds(@Param("caseId") Long caseId);

    /**
     * 结案或升级时一次性作废本案所有待回应邀请。
     *
     * <p>不能只靠调度器：第三票定案发生在 {@code vote()} 里，
     * 那一刻若不作废，被邀请人看到的仍是「待回应」，点进去却已被判完。
     */
    @Modifying
    @Query("""
            update JuryInvite i set i.status = com.campus.bounty.dispute.JuryInviteStatus.CANCELLED
            where i.caseId = :caseId and i.status = com.campus.bounty.dispute.JuryInviteStatus.PENDING
            """)
    int cancelPending(@Param("caseId") Long caseId);
}
