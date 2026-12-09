package com.campus.bounty.dispute;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface DisputeCaseRepository extends JpaRepository<DisputeCase, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from DisputeCase c where c.id = :id")
    Optional<DisputeCase> findByIdForUpdate(@Param("id") Long id);

    /** 同一订单同时只能有一个进行中的案件，否则两套流程会各改各的状态 */
    Optional<DisputeCase> findFirstByOrderIdAndStatusInOrderByIdDesc(Long orderId, Collection<CaseStatus> statuses);

    List<DisputeCase> findByOrderIdOrderByIdDesc(Long orderId);

    List<DisputeCase> findByAppellantIdOrRespondentIdOrderByIdDesc(Long appellantId, Long respondentId);

    /** 助手用：限量版本。案件实体很宽，全量取回再截断等于白读几十列 */
    List<DisputeCase> findByAppellantIdOrRespondentIdOrderByIdDesc(Long appellantId, Long respondentId,
                                                                  Pageable pageable);

    List<DisputeCase> findByStatusInOrderByIdDesc(Collection<CaseStatus> statuses);

    List<DisputeCase> findByStatus(CaseStatus status);

    /** 只取所属订单 id：先锁订单再锁案件，不能让预读把案件实体放进一级缓存 */
    @Query("select c.orderId from DisputeCase c where c.id = :id")
    Optional<Long> findOrderIdById(@Param("id") Long id);

    /** 同一笔退款只能申诉一次：判过就算了，不能反复开庭消耗管理员 */
    long countByOrderIdAndCaseType(Long orderId, CaseType caseType);

    List<DisputeCase> findByStatusAndRespondDeadlineLessThanEqual(CaseStatus status, LocalDateTime now);

    List<DisputeCase> findByStatusAndVoteDeadlineLessThanEqual(CaseStatus status, LocalDateTime now);

    /**
     * 需要推进的案件：投票已到期，<b>或</b>某一轮的触发点已过还没发。
     *
     * <p>只查 {@code vote_deadline <= now} 会让轮次永远不触发——
     * 递补的全部意义就在于「还没到期，但要再喊一轮人」。
     */
    @Query("""
            select c.id from DisputeCase c
            where c.status = com.campus.bounty.dispute.CaseStatus.VOTING and c.verdictId is null
              and (c.voteDeadline <= :now
                   or (c.juryRound < 1 and c.votingStartedAt <= :round1Before)
                   or (c.juryRound < 2 and c.votingStartedAt <= :round2Before))
            order by c.id
            """)
    List<Long> findVotingDueForSweep(@Param("now") LocalDateTime now,
                                     @Param("round1Before") LocalDateTime round1Before,
                                     @Param("round2Before") LocalDateTime round2Before,
                                     org.springframework.data.domain.Pageable page);

    List<DisputeCase> findByStageAndStatusAndVoteDeadlineAfterAndVerdictIdIsNullOrderByVoteDeadlineAsc(
            CaseStage stage, CaseStatus status, LocalDateTime now);
}
