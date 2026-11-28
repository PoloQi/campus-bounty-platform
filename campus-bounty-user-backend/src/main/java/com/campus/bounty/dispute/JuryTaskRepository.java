package com.campus.bounty.dispute;

import com.campus.bounty.credit.JuryFactRow;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface JuryTaskRepository extends JpaRepository<JuryTask, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from JuryTask t where t.id = :id")
    Optional<JuryTask> findByIdForUpdate(@Param("id") Long id);

    List<JuryTask> findByCaseIdOrderByIdAsc(Long caseId);

    Optional<JuryTask> findByCaseIdAndJurorId(Long caseId, Long jurorId);

    List<JuryTask> findByJurorIdAndVoteIsNullOrderByExpireAtAsc(Long jurorId);

    List<JuryTask> findByJurorIdOrderByIdDesc(Long jurorId);

    /**
     * 某时间段内的有效评审事实：投过票<b>且</b>案件已有终局裁决单。
     * 未结案的票不进分母——此刻无法判断他投得对不对，算进去等于奖励瞎猜。
     */
    @Query("""
            select new com.campus.bounty.credit.JuryFactRow(t.jurorId, t.vote, c.liability)
            from JuryTask t, DisputeCase c
            where c.id = t.caseId
              and t.votedAt is not null
              and c.verdictId is not null
              and t.votedAt >= :from and t.votedAt < :to
            """)
    List<JuryFactRow> findEffectiveFacts(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    long countByCaseIdAndVote(Long caseId, PartyRole vote);

    long countByCaseId(Long caseId);

    List<JuryTask> findByJurorIdAndRewardStatusAndVotedAtGreaterThanEqualAndVotedAtLessThan(
            Long jurorId, String rewardStatus, LocalDateTime start, LocalDateTime end);

    /** 钱包锁内使用当前读汇总日奖励，避免 MySQL 可重复读快照漏掉刚完成的其他案件奖励。 */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("""
            select t from JuryTask t
            where t.jurorId = :jurorId and t.rewardStatus = 'GRANTED'
              and t.votedAt >= :start and t.votedAt < :end
            """)
    List<JuryTask> findGrantedRewardsForUpdate(@Param("jurorId") Long jurorId,
                                                @Param("start") LocalDateTime start,
                                                @Param("end") LocalDateTime end);

    @Query("""
            select count(t.id) from JuryTask t
            left join com.campus.bounty.wallet.WalletLog l on l.id = t.rewardLogId
            where (t.rewardStatus = 'GRANTED'
                   and (t.rewardLogId is null or l.id is null or l.type <> 'JURY_REWARD'
                        or l.account <> com.campus.bounty.wallet.WalletAccount.AVAILABLE
                        or l.userId <> t.jurorId or t.rewardAmount is null
                        or l.amount <> t.rewardAmount or t.rewardAmount <= 0))
               or (t.rewardStatus = 'DAILY_CAPPED'
                   and (t.rewardLogId is not null or coalesce(t.rewardAmount, 0) <> 0))
               or (t.rewardStatus is not null and t.rewardStatus not in ('GRANTED', 'DAILY_CAPPED'))
            """)
    long countBrokenRewards();

    @Query("""
            select count(l.id) from com.campus.bounty.wallet.WalletLog l
            left join JuryTask t on t.rewardLogId = l.id
            where l.type = 'JURY_REWARD' and t.id is null
            """)
    long countOrphanRewardLogs();
}
