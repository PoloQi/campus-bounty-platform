package com.campus.bounty.credit;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public interface CreditEventRepository extends JpaRepository<CreditEvent, Long> {
    Page<CreditEvent> findByUserIdOrderByIdDesc(Long userId, Pageable pageable);

    /**
     * 账本恒等式的左半边：某条轨上全部实际生效增量之和。
     * coalesce 兜住无行（SUM 空集返回 null），否则调用方要对 null 做判断，容易漏。
     */
    @Query("select coalesce(sum(e.delta), 0) from CreditEvent e where e.userId = :userId and e.track = :track")
    BigDecimal sumDelta(@Param("userId") Long userId, @Param("track") String track);

    /** 幂等闸门：同一张来源单据只能折算一次 */
    boolean existsByRefTypeAndRefIdAndEventType(String refType, Long refId, String eventType);

    /** 培训加分的每月上限判定 */
    @Query("""
            select coalesce(sum(e.delta), 0) from CreditEvent e
            where e.userId = :userId and e.eventType = 'TRAINING' and e.createdAt >= :since
            """)
    BigDecimal sumTrainingDeltaSince(@Param("userId") Long userId, @Param("since") LocalDateTime since);
}
