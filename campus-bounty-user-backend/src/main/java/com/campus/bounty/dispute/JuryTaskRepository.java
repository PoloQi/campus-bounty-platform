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

    /**
     * 邀请候选池：一条查询取完所有合格的人，排序在 Java 里做。
     *
     * <p>不在这里 order by 擅长度——那需要把「历史同分类票数」也塞进同一个查询，
     * SQL 会变成一个四表连接加两个相关子查询，2 连接池下反而更慢。
     * 先按履约分粗排拿一页，再批量补两个统计列，擅长度排序在内存里完成。
     *
     * <p>{@code excluded} 必须非空：H2 与 MySQL 对空 {@code IN ()} 的处理不一致，
     * 调用方负责塞一个不存在的 id 进去。
     */
    @Query("""
            select new com.campus.bounty.dispute.JurorCandidate(
              u.id, coalesce(c.fulfilPoints, :defaultFulfil))
            from User u
            left join com.campus.bounty.credit.UserCredit c on c.userId = u.id
            where u.role = 'STUDENT' and u.status = 'ACTIVE'
              and coalesce(c.fulfilPoints, :defaultFulfil) >= :juryFloor
              and coalesce(c.creditScore, :priorMean) >= :minRepute
              and not exists (select s.id from JurorStat s
                              where s.userId = u.id and s.suspendedUntil > :now)
              and u.id not in :excluded
              and (select count(o.id) from com.campus.bounty.trade.TradeOrder o
                   where o.status in (com.campus.bounty.trade.OrderStatus.COMPLETED,
                                      com.campus.bounty.trade.OrderStatus.AFTER_SALE,
                                      com.campus.bounty.trade.OrderStatus.REFUNDED)
                     and (o.buyerId = u.id or o.sellerId = u.id)) >= :minCompleted
              and (select count(i.id) from JuryInvite i
                   where i.jurorId = u.id
                     and i.status = com.campus.bounty.dispute.JuryInviteStatus.PENDING
                     and i.expireAt > :now) < :maxActiveInvites
            order by coalesce(c.fulfilPoints, :defaultFulfil) desc, u.id asc
            """)
    List<JurorCandidate> findEligibleJurors(@Param("defaultFulfil") java.math.BigDecimal defaultFulfil,
                                            @Param("juryFloor") java.math.BigDecimal juryFloor,
                                            @Param("priorMean") java.math.BigDecimal priorMean,
                                            @Param("minRepute") java.math.BigDecimal minRepute,
                                            @Param("minCompleted") long minCompleted,
                                            @Param("maxActiveInvites") int maxActiveInvites,
                                            @Param("now") LocalDateTime now,
                                            @Param("excluded") List<Long> excluded,
                                            org.springframework.data.domain.Pageable page);

    /** 历史「同分类」有效投票数：分类来自案件所属订单的交易帖 */
    @Query("""
            select new com.campus.bounty.dispute.JurorMatchRow(t.jurorId, count(t.id))
            from JuryTask t, DisputeCase c, com.campus.bounty.trade.TradeOrder o,
                 com.campus.bounty.trade.TradePost p
            where t.caseId = c.id and o.id = c.orderId and p.id = o.postId
              and t.votedAt is not null and c.verdictId is not null
              and t.jurorId in :jurorIds
              and p.category = :category
            group by t.jurorId
            """)
    List<JurorMatchRow> countEffectiveVotesByCategory(@Param("jurorIds") List<Long> jurorIds,
                                                      @Param("category") String category);

    /** 历史「同争议事由」有效投票数 */
    @Query("""
            select new com.campus.bounty.dispute.JurorMatchRow(t.jurorId, count(t.id))
            from JuryTask t, DisputeCase c
            where t.caseId = c.id
              and t.votedAt is not null and c.verdictId is not null
              and t.jurorId in :jurorIds
              and c.reasonCode = :reasonCode
            group by t.jurorId
            """)
    List<JurorMatchRow> countEffectiveVotesByReasonCode(@Param("jurorIds") List<Long> jurorIds,
                                                        @Param("reasonCode") ReasonCode reasonCode);

    /** 近 N 天投票数：活跃的人优先，避免每次都只喊同一批人 */
    @Query("""
            select new com.campus.bounty.dispute.JurorMatchRow(t.jurorId, count(t.id))
            from JuryTask t
            where t.jurorId in :jurorIds and t.votedAt >= :since
            group by t.jurorId
            """)
    List<JurorMatchRow> countRecentVotes(@Param("jurorIds") List<Long> jurorIds,
                                         @Param("since") LocalDateTime since);

    /** 本案已投票或已建任务的评审员，邀请时必须排除 */
    @Query("select t.jurorId from JuryTask t where t.caseId = :caseId")
    List<Long> findJurorIdsByCaseId(@Param("caseId") Long caseId);
}
