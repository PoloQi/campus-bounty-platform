package com.campus.bounty.credit;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

public interface CreditEventRepository extends JpaRepository<CreditEvent, Long> {
    Page<CreditEvent> findByUserIdOrderByIdDesc(Long userId, Pageable pageable);

    /**
     * 某条轨在给定时刻之前的最后一条记录。
     * 月初重置要知道「上上月末是多少分」，而快照只保留当前值，只能从流水回捞。
     */
    Optional<CreditEvent> findFirstByUserIdAndTrackAndCreatedAtLessThanOrderByIdDesc(
            Long userId, String track, LocalDateTime before);

    /**
     * 账本恒等式的左半边：某条轨上全部实际生效增量之和。
     * coalesce 兜住无行（SUM 空集返回 null），否则调用方要对 null 做判断，容易漏。
     */
    @Query("select coalesce(sum(e.delta), 0) from CreditEvent e where e.userId = :userId and e.track = :track")
    BigDecimal sumDelta(@Param("userId") Long userId, @Param("track") String track);

    /**
     * 幂等闸门：同一个人在同一张来源单据上只能被折算一次。
     *
     * <p>必须带上 userId：案件、订单这类来源 id 对「每个参与者」都相同，
     * 少了这一维，同一案件的第二名陪审员、同一订单的买家侧事件都会被静默吞掉。
     */
    boolean existsByUserIdAndRefTypeAndRefIdAndEventType(Long userId, String refType, Long refId, String eventType);

    /** 培训加分的每月上限判定 */
    @Query("""
            select coalesce(sum(e.delta), 0) from CreditEvent e
            where e.userId = :userId and e.eventType = 'TRAINING' and e.createdAt >= :since
            """)
    BigDecimal sumTrainingDeltaSince(@Param("userId") Long userId, @Param("since") LocalDateTime since);
}
